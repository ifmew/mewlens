"""Optical screen measurements only. These helpers never send input or click."""
import math
import re
from statistics import median

from PIL import Image, ImageChops, ImageFilter


def _finite(value):
    return type(value) in (int, float) and abs(value) < math.inf


def _inside(point, size, *, edge=False):
    return (isinstance(point, (list, tuple)) and len(point) == 2
            and all(_finite(x) and 0 <= x and (x <= n if edge else x < n)
                    for x, n in zip(point, size)))


def _size(size):
    if not (isinstance(size, (list, tuple)) and len(size) == 2
            and all(type(n) is int and 1 <= n <= 16384 for n in size)):
        raise ValueError("expected a positive integer width and height")
    return tuple(size)


def _box(size, roi):
    if roi is None:
        return 0, 0, *size
    if (not isinstance(roi, (list, tuple)) or len(roi) != 4
            or not all(type(n) is int for n in roi)
            or not 0 <= roi[0] < roi[2] <= size[0] or not 0 <= roi[1] < roi[3] <= size[1]):
        raise ValueError("ROI must lie inside the screen (left, top, right, bottom)")
    return tuple(roi)


def _projection(photo_size, corners, size, roi):
    """Map TL, TR, BR, BL photo edges to the screen; sample an optional ROI directly.

    Corners are eight numbers or four pairs in the actual JPEG's coordinate system.
    Supply the same screen size for all frames of a sequence. Without it we estimate
    dimensions from the longer opposite edges, not the display's native resolution.
    """
    if not isinstance(corners, (list, tuple)):
        raise ValueError("screen corners missing")
    if len(corners) == 8:
        corners = list(zip(corners[::2], corners[1::2]))
    if len(corners) != 4 or not all(_inside(p, photo_size, edge=True) for p in corners):
        raise ValueError("invalid screen corners")
    points = list(corners)
    for i, (x, y) in enumerate(points):
        u, v = points[i-1]
        s, t = points[(i+1) % 4]
        if (x-u)*(t-y) - (y-v)*(s-x) < 1:
            raise ValueError("screen must be a clockwise convex quadrilateral")
    (x0, y0), (x1, y1), (x2, y2), (x3, y3) = points
    if x1 <= x0 or x2 <= x3 or y2 <= y1 or y3 <= y0:
        raise ValueError("expected upright TL, TR, BR, BL order")
    if size is None:
        edges = [math.dist(points[i], points[(i+1) % 4]) for i in range(4)]
        size = round(max(edges[::2])), round(max(edges[1::2]))
    w, h = _size(size)
    left, top, right, bottom = _box((w, h), roi)
    if (right-left)*(bottom-top) > 16_777_216:
        raise ValueError("output too large; select a smaller region")

    # Inverse projective transform from the unit square, followed by the ROI shift.
    # Pillow QUAD interpolates bilinearly, which bows lines on a tilted screen.
    dx, dy, ex, ey = x1-x2, y1-y2, x3-x2, y3-y2
    sx, sy = x0-x1+x2-x3, y0-y1+y2-y3
    det = dx*ey - dy*ex
    g, k = (sx*ey - sy*ex)/det, (dx*sy - dy*sx)/det
    a, b = (x1*(1+g)-x0)/w, (x3*(1+k)-x0)/h
    d, e = (y1*(1+g)-y0)/w, (y3*(1+k)-y0)/h
    g, k = g/w, k/h
    z = 1 + g*left + k*top
    coeffs = (a, b, x0+a*left+b*top, d, e, y0+d*left+e*top, g, k)
    return (right-left, bottom-top), tuple(c/z for c in coeffs)


def _bounds(output, coeffs):
    a, b, c, d, e, f, g, k = coeffs
    points = []
    for x in (0, output[0]):
        for y in (0, output[1]):
            z = 1 + g*x + k*y
            points.append(((a*x+b*y+c)/z, (d*x+e*y+f)/z))
    xs, ys = zip(*points)
    return min(xs), min(ys), max(xs), max(ys)


def photo_box(corners, size, roi):
    """Project the screen ROI into the phone's 1080p finder with room for drift."""
    l, t, r, b = _bounds(*_projection((1920, 1080), corners, size, roi))
    return [max(0, math.floor(l)-20), max(0, math.floor(t)-20),
            min(1920, math.ceil(r)+20), min(1080, math.ceil(b)+20)]


def rectify(image, corners, size=None, roi=None, *, crop=None, full_size=None):
    """Sample a screen rectangle from a full JPEG or a positioned phone crop."""
    output, coeffs = _projection(full_size if crop is not None else image.size, corners, size, roi)
    if crop is not None:
        x, y, right, bottom = _box(_size(full_size), crop)
        l, t, r, b = _bounds(output, coeffs)
        if (image.size != (right-x, bottom-y) or l < x-1e-6 or t < y-1e-6
                or r > right+1e-6 or b > bottom+1e-6):
            raise ValueError("screen moved outside the phone crop")
        a, b, c, d, e, f, g, k = coeffs
        coeffs = a-x*g, b-x*k, c-x, d-y*g, e-y*k, f-y, g, k
    return image.transform(output, Image.Transform.PERSPECTIVE, coeffs, Image.Resampling.BICUBIC)


def near_edge_corners(image):
    """Recover a nearly full 16:9 photo when the low-res finder loses the bezel.

    Fit four separate dark-to-light transitions. Reject uncertain fits, cropped
    intersections and small internal windows. Never extrapolate a lost corner.
    """
    if image.size not in ((1920, 1080), (3840, 2160)):
        return None
    gray = image.convert("L")
    if gray.width != 1920:
        gray = gray.resize((1920, 1080), Image.Resampling.BOX)
    w, h = gray.size
    px = gray.load()

    def edge(horizontal, far):
        length, depth = (w, h) if horizontal else (h, w)
        step = -1 if far else 1
        origin = depth-1 if far else 0
        points = []
        for i in range(41):
            t = round(length*(.2 + .015*i))
            def sample(d):
                return px[t,d] if horizontal else px[d,t]
            for d in range(origin+step*5, origin+step*(depth//5), step):
                if (sample(d-4*step) < 68 and sample(d-2*step) < 85
                        and sample(d+2*step) > 90 and sample(d+6*step) > 85
                        and sample(d+2*step)-sample(d-2*step) >= 58):
                    points.append((t, d+step))
                    break
        if len(points) < 32:
            return None
        slope = median((b-y)/(a-x) for x,y in points for a,b in points if a-x > length*.16)
        offset = median(y-x*slope for x,y in points)
        good = [(x,y) for x,y in points if abs(y-offset-x*slope) <= 3]
        if abs(slope) > .15 or len(good) < 32 or good[-1][0]-good[0][0] < length*.48:
            return None
        return slope, offset

    left, right, top, bottom = (edge(i >= 2, i%2) for i in range(4))
    if None in (left, right, top, bottom):
        return None
    result = []
    margin = 1.
    for (a,b), (c,d) in ((left,top), (right,top), (right,bottom), (left,bottom)):
        x = (b+a*d)/(1-a*c)
        y = c*x+d
        margin = min(margin, x/w, y/h, 1-x/w, 1-y/h)
        result.extend((round(x*image.width/w), round(y*image.height/h)))
    return result if .002 <= margin <= .03 else None


def supports_fixed(image, corners):
    """Check a manual calibration against visible bezel edges if tracking drops."""
    points = list(zip(corners[::2], corners[1::2])) if len(corners)==8 else list(corners)
    if len(points)!=4 or not all(_inside(p, image.size) for p in points):
        return False
    gray = image.convert("L")
    distance = max(3, round(gray.width/160))
    supported = 0
    for i,(dx,dy) in enumerate(((0,1),(-1,0),(0,-1),(1,0))):
        x,y = points[i]
        a,b = points[(i+1)%4]
        hits = 0
        for n in range(1,21):
            u,v = round(x+(a-x)*n/21), round(y+(b-y)*n/21)
            outside = u-dx*distance, v-dy*distance
            inside = u+dx*distance, v+dy*distance
            if _inside(outside,gray.size) and _inside(inside,gray.size):
                dark = gray.getpixel(outside)
                hits += dark < 100 and gray.getpixel(inside)-dark > 35
        supported += hits >= 12
    return supported >= 3


def _motion(first, second, jitter):
    """Register small integer camera translations using sparse samples, then compare RGB."""
    w, h = first.size
    pad = min(jitter, (w-1)//4, (h-1)//4)

    def box(x, y):
        return pad+x, pad+y, w-pad+x, h-pad+y

    offset = (0, 0)
    if pad:
        size = (min(96, w-2*pad), min(64, h-2*pad))
        reference = first.resize(size, Image.Resampling.NEAREST, box(0, 0)).convert("L")

        def cost(delta):
            sample = second.resize(size, Image.Resampling.NEAREST, box(*delta)).convert("L")
            error = sum(ImageChops.difference(reference, sample).tobytes())
            return error, abs(delta[0])+abs(delta[1])

        shifts = range(-pad, pad+1)
        offset = min(((x, y) for x in shifts for y in shifts), key=cost)
    diff = ImageChops.difference(first.crop(box(0, 0)), second.crop(box(*offset)))
    r, g, b = diff.split()
    changed = sum(ImageChops.lighter(r, ImageChops.lighter(g, b)).histogram()[40:])
    return changed, changed >= max(1, math.ceil(diff.width*diff.height*.002))


class Stability:
    """A stable run needs fresh frames and elapsed time. Frame one is the baseline."""

    def __init__(self, roi=None, *, samples=3, quiet_ms=150, require_change=False, jitter=2):
        if (type(samples) is not int or samples < 2 or type(quiet_ms) is not int or quiet_ms < 0
                or type(jitter) is not int or not 0 <= jitter <= 4):
            raise ValueError("invalid stability thresholds")
        self.roi = tuple(roi) if isinstance(roi, list) else roi
        self.minimum, self.quiet_ms = samples, quiet_ms
        self.require_change, self.jitter = require_change, jitter
        self.frame_id = self.time_ms = -1
        self.samples = self.stable_samples = 0
        self.first = self.anchor = None

    def update(self, image, frame_id, time_ms):
        if not all(type(n) is int and n >= 0 for n in (frame_id, time_ms)):
            raise ValueError("invalid frame metadata")
        if frame_id <= self.frame_id or time_ms <= self.time_ms:
            return dict(fresh=False, settled=False, samples=self.samples,
                        change_detected=None, changed_pixels=None)
        current = image.crop(_box(image.size, self.roi)).convert("RGB")
        if self.first is None:
            self.first = self.anchor = current
            self.size = image.size
            self.since = time_ms
            changed, different, moving = 0, False, False
        else:
            if self.size != image.size:
                raise ValueError("frame size changed; restart observation")
            changed, different = _motion(self.first, current, self.jitter)
            # Keep the beginning of the quiet interval so slow scrolling cannot
            # pass by changing just a few pixels from one frame to the next.
            moving = (different if self.anchor is self.first
                      else _motion(self.anchor, current, self.jitter)[1])
        if moving:
            self.stable_samples, self.since = 0, time_ms
            self.anchor = current
        self.frame_id, self.time_ms = frame_id, time_ms
        self.samples += 1
        self.stable_samples += 1
        settled = (self.stable_samples >= self.minimum and time_ms-self.since >= self.quiet_ms
                   and (different or not self.require_change))
        return dict(fresh=True, settled=settled, samples=self.samples, stable_samples=self.stable_samples,
                    change_detected=different, changed_pixels=changed, quiet_ms=time_ms-self.since)


def _faint_cursor(frame, mask, ref, pixels, nx, ny, contrast):
    """Match a photographed arrow using local contrast, independent of background brightness."""
    dark = pixels[:max(8, len(pixels)//16)]
    light = pixels[-max(8, len(pixels)//16):]
    # Use separated pairs along the outline. The exact normalized correlation
    # below must confirm the whole shape; these tests only bound the search.
    votes = None
    selected = []
    for _ in range(6):
        _, x, y = max(dark, key=lambda p: min(((p[1]-u)**2+(p[2]-v)**2 for u,v in selected),
                                              default=255-p[0]))
        selected.append((x, y))
        _, a, b = min(light, key=lambda p: (p[1]-x)**2+(p[2]-y)**2)
        bright = frame.crop((a, b, a+nx, b+ny))
        dim = frame.crop((x, y, x+nx, y+ny))
        hit = ImageChops.subtract(bright, dim).point(lambda d: int(d >= contrast*.27))
        votes = hit if votes is None else ImageChops.add(votes, hit)
    hits = votes.point(lambda v: 255 if v >= 4 else 0)
    samples = [i for i, v in enumerate(mask.tobytes()) if v]
    values = ref.tobytes()
    count = len(samples)
    mean = sum(values[i] for i in samples)/count
    centered = [values[i]-mean for i in samples]
    energy = sum(d*d for d in centered)
    if not energy:
        return None, 0.
    def correlation(tile):
        vals = [tile[i] for i in samples]
        power = sum(v*v for v in vals) - sum(vals)**2/count
        if not .2*energy <= power <= 5*energy:
            return 0.
        return sum(a*b for a,b in zip(vals,centered))/math.sqrt(power*energy)

    scores = []
    for index, match in enumerate(re.finditer(b"\\xff", hits.tobytes())):
        if index >= 3000:
            return None, 0.
        y, x = divmod(match.start(), nx)
        tile = frame.crop((x,y,x+ref.width,y+ref.height)).tobytes()
        score = correlation(tile)
        if .63 < score < .98:
            # Rectification can shift the thin edges by half a pixel.
            for dx in (-.5, 0., .5):
                for dy in (-.5, 0., .5):
                    if (dx or dy) and 0 <= x+dx <= nx-1 and 0 <= y+dy <= ny-1:
                        shifted = frame.transform(ref.size, Image.Transform.AFFINE,
                            (1,0,x+dx,0,1,y+dy), Image.Resampling.BILINEAR)
                        score = max(score, correlation(shifted.tobytes()))
        scores.append((score,x,y))
    if not scores:
        return None, 0.
    score, x, y = max(scores)
    if score < .84 or any(s >= score-.075 and max(abs(x-u),abs(y-v))>2 for s,u,v in scores):
        return None, 0.
    return (x,y), min(1.,score)


def locate_cursor(image, template, *, hotspot=(0, 0), roi=None):
    """Find one distinctive cursor at the calibrated scale; refuse missing/ambiguous hits.

    Transparent pixels are ignored. The returned hotspot is in absolute screen pixels.
    Confidence measures visual similarity, not a probability or permission to click.
    """
    left, top, right, bottom = _box(image.size, roi)
    w, h = template.size
    if not _inside(hotspot, (w, h)) or max(w, h) > 128:
        raise ValueError("invalid cursor size or hotspot")
    nx, ny = right-left-w+1, bottom-top-h+1
    if min(nx, ny) < 1:
        raise ValueError("cursor larger than search area")
    mask = template.convert("RGBA").getchannel("A").point(lambda a: 255 if a >= 128 else 0)
    ref = template.convert("L")
    pixels = sorted((v, i % w, i // w) for i, (v, alpha)
                    in enumerate(zip(ref.tobytes(), mask.tobytes())) if alpha)
    if len(pixels) < 12 or pixels[-4][0] - pixels[3][0] < 30:
        return None, 0.0
    # Screen the whole image in Pillow's native loops, using separated dark and light
    # samples. Only surviving candidates pay for full masked template comparison.
    frame = image.crop((left, top, right, bottom)).convert("L")
    contrast = pixels[-4][0] - pixels[3][0]
    if contrast < 100:
        if len(pixels) < 48 or len(pixels) > 4096:
            return None, 0.
        pos, score = _faint_cursor(frame, mask, ref, pixels, nx, ny, contrast)
        if pos is None:
            return None, 0.
        return (left+pos[0]+hotspot[0],top+pos[1]+hotspot[1]), score
    dark = [p for p in pixels if p[0] <= pixels[3][0]+contrast*.12]
    light = [p for p in pixels if p[0] >= pixels[-4][0]-contrast*.12]
    hits = None
    for pool in (dark, light):
        # Prefer samples inside a stroke. At its edge a fractional shift introduced
        # by rectification can turn an otherwise black sample grey or even white.
        coords = {(x, y) for _, x, y in pool}
        def support(p):
            return sum((p[1]+i, p[2]+j) in coords for i in (-1, 0, 1) for j in (-1, 0, 1))
        pool = sorted(pool, key=support, reverse=True)[:max(4, len(pool)//3)]
        chosen = []
        for _ in range(4):
            def distance(p):
                return min((p[1]-x)**2 + (p[2]-y)**2 for x, y in chosen)
            v, x, y = max(pool, key=distance) if chosen else pool[0]
            chosen.append((x, y))
            sample = frame.crop((x, y, x+nx, y+ny)).point(lambda c: abs(c-v)//8)
            hits = sample if hits is None else ImageChops.add(hits, sample)
    hits = hits.point(lambda d: 255 if d <= contrast*.2 else 0)
    candidates = []
    for match in re.finditer(b"\xff", hits.tobytes()):
        if len(candidates) >= 512:
            return None, 0.0
        y, x = divmod(match.start(), nx)
        tile = frame.crop((x, y, x+w, y+h))
        hist = ImageChops.difference(ref, tile).histogram(mask)
        error = sum(i*n for i, n in enumerate(hist))/len(pixels)
        candidates.append((error, x, y))
    if not candidates:
        return None, 0.0
    error, x, y = min(candidates)
    if error > contrast*.18 or any(e <= max(error+8, contrast*.18)
                                  and max(abs(x-u), abs(y-v)) > 2 for e, u, v in candidates):
        return None, 0.0
    return (left+x+hotspot[0], top+y+hotspot[1]), 1-error/contrast


def hover_cursor(before, current, template, hotspot, hitbox):
    """Recover a faint arrow on dark lettering using an unobstructed reference.

    Only valid after a known move from outside the button. Require all possible
    hotspot locations to fall within the operator's verified inner rectangle.
    """
    w, h = template.size
    if current.size != before.size or w*h > 1200 or min(w,h) < 6:
        return None
    l,t,r,b = _box(current.size, hitbox)
    a,c = max(0,l-w),max(0,t-h)
    area = (a,c,min(current.width,r+w),min(current.height,b+h))
    old, new = (im.crop(area).convert("L") for im in (before,current))
    diff = ImageChops.difference(old,new).point(lambda v: 255 if v >= 30 else 0)
    # Reject isolated camera/JPEG noise. Keep only clusters with at least
    # three changed pixels per 3x3 neighborhood.
    clean_diff = ImageChops.darker(diff, diff.filter(ImageFilter.RankFilter(3,6)))
    if clean_diff.histogram()[255] >= 8:
        diff = clean_diff
    elif clean_diff.histogram()[255] < 4:
        return None
    if diff.histogram()[255] < 8:
        return None
    x0,y0,x1,y1 = diff.getbbox()
    if x1-x0>w or y1-y0>h:
        return None
    ox,oy = hotspot
    if not (l <= a+x1-w+ox <= a+x0+ox < r and t <= c+y1-h+oy <= c+y0+oy < b):
        return None
    ref = template.convert("L").tobytes()
    mask = template.convert("RGBA").getchannel("A").tobytes()
    scores = []
    for y in range(y1-h,y0+1):
        for x in range(x1-w,x0+1):
            box = (x,y,x+w,y+h)
            prev = old.crop(box).tobytes()
            fresh = new.crop(box).tobytes()
            # Ignore the dark letters themselves. Verify the cursor outline on
            # the remaining background, independently of the changed text pixels.
            cut = max(150, max(prev)-6)
            clean = [i for i,v in enumerate(prev) if v>=cut and mask[i]>=128]
            n = len(clean)
            if n < w*h*.25:
                continue
            mean = sum(ref[i] for i in clean)/n
            shift = sum(fresh[i]-prev[i] for i in clean)/n
            u = [ref[i]-mean for i in clean]
            v = [fresh[i]-prev[i]-shift for i in clean]
            energy = sum(i*i for i in u)*sum(i*i for i in v)
            if energy > 0:
                scores.append((sum(i*j for i,j in zip(u,v))/math.sqrt(energy),x,y))
    if not scores:
        return None
    score,x,y = max(scores)
    if score < .65 or any(s>score-.08 and max(abs(x-i),abs(y-j))>2 for s,i,j in scores):
        return None
    return (a+x+ox,c+y+oy)


def calibrate_gain(size, trials):
    """Estimate px/HID unit from confirmed (before_xy, sent_dxdy, after_xy) trials.

    Require isolated horizontal and vertical movements. Exclude clipped, ambiguous
    and very short observations rather than inferring a target from stale frames.
    """
    size = _size(size)
    measurements = ([], [])
    for before, sent, after in trials:
        for point in (before, after):
            if not _inside(point, size) or any(x <= 0 or x >= n-1 for x, n in zip(point, size)):
                raise ValueError("cursor missing or at screen boundary")
        if (not isinstance(sent, (list, tuple)) or len(sent) != 2
                or not all(type(n) is int for n in sent)
                or (sent[0] == 0) == (sent[1] == 0)):
            raise ValueError("need a single-axis HID movement")
        axis = 0 if sent[0] else 1
        shift = after[axis] - before[axis]
        if (not 8 <= abs(sent[axis]) <= 4096 or abs(shift) < 6
                or abs(after[1-axis]-before[1-axis]) > 3
                or not .05 <= shift/sent[axis] <= 32):
            raise ValueError("invalid observed movement")
        measurements[axis].append(shift/sent[axis])
    if not all(measurements):
        raise ValueError("need measurements for both axes")
    gains = tuple(map(median, measurements))
    if any(abs(n-g) > g*.4 for values, g in zip(measurements, gains) for n in values):
        raise ValueError("inconsistent gain; check acceleration, scale and camera")
    return gains


class CursorGuide:
    """Turn successive verified hotspot positions into bounded relative HID moves."""

    def __init__(self, size, target, *, gain=(1, 1), tolerance=4, max_steps=8):
        self.size = _size(size)
        if not _inside(target, self.size):
            raise ValueError("target outside screen")
        if (not isinstance(gain, (list, tuple)) or len(gain) != 2
                or not all(_finite(g) and .05 <= g <= 32 for g in gain)):
            raise ValueError("invalid screen-pixels-per-HID calibration")
        if (not _finite(tolerance) or tolerance < 0 or type(max_steps) is not int
                or not 1 <= max_steps <= 32):
            raise ValueError("invalid correction limits")
        self.gain, self.target = list(gain), tuple(target)
        self.tolerance, self.max_steps = tolerance, max_steps
        self.steps = 0
        self.previous = self.done = None

    def _finish(self, reason):
        self.done = dict(status="arrived" if reason == "target" else "stop", reason=reason)
        return self.done.copy()

    def step(self, position, confidence=1.0):
        if self.done is not None:
            return self.done.copy()
        if not _finite(confidence) or not .82 <= confidence <= 1 or position is None:
            return self._finish("low_confidence")
        if not _inside(position, self.size):
            return self._finish("outside")
        if any(x <= 0 or x >= n-1 for x, n in zip(position, self.size)):
            return self._finish("boundary")
        error = math.dist(position, self.target)
        if error <= self.tolerance:
            return self._finish("target")
        if self.steps >= self.max_steps:
            return self._finish("step_limit")
        if self.previous is not None:
            if error >= math.dist(self.previous, self.target) - .25:
                return self._finish("no_progress")
            for axis, sent in enumerate(self.sent):
                if abs(sent) < 4:
                    continue
                actual = (position[axis]-self.previous[axis])/sent
                if actual <= 0 or actual > 4*self.gain[axis]:
                    return self._finish("unexpected_motion")
                self.gain[axis] = .25*self.gain[axis] + .75*actual
        residual = [(t-x)/g for t, x, g in zip(self.target, position, self.gain)]
        factor = min(.8, 384/max(map(abs, residual)))
        self.sent = tuple(round(d*factor) for d in residual)
        if self.sent == (0, 0):
            return self._finish("below_resolution")
        self.previous = tuple(position)
        self.steps += 1
        return dict(status="move", dx=self.sent[0], dy=self.sent[1])
