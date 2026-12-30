"""Opt-in, read-only comparison of alternative focus points on a fixed screen."""
from statistics import mean

from PIL import Image, ImageChops, ImageStat

from .phone import Stop


def edge_score(image):
    """Normalized first difference energy. Only compare the same still ROI at the same size."""
    gray = image.convert("L")
    w, h = gray.size
    if min(w, h) < 8:
        return 0.
    var = ImageStat.Stat(gray).var[0]
    if var < 64:
        return 0.
    dx = ImageChops.difference(gray.crop((1,0,w,h)), gray.crop((0,0,w-1,h)))
    dy = ImageChops.difference(gray.crop((0,1,w,h)), gray.crop((0,0,w,h-1)))
    return round(100*(ImageStat.Stat(dx).rms[0]**2+ImageStat.Stat(dy).rms[0]**2)/var, 2)


def _focus_point(frame, corners, size, roi):
    # A metering area is 240x144 preview pixels. Bilinear interpolation to
    # its approximate center suffices; reading uses the exact homography.
    l,t,r,b = roi
    u,v = (l+r)/(2*size[0]), (t+b)/(2*size[1])
    weights = ((1-u)*(1-v),u*(1-v),u*v,(1-u)*v)
    flat = list(corners) if len(corners) == 8 else [v for pair in corners for v in pair]
    zoom = (frame.zoom or 1.)/(frame.preview_zoom or 1.)
    point = []
    for axis,dim in enumerate((1920,1080)):
        center = sum(flat[i*2+axis]*weight for i,weight in enumerate(weights))
        relative = center/frame.image.size[axis]-.5
        point.append(max(0,min(dim-1,round(dim*(.5+relative/zoom)))))
    return tuple(point)


def compare_detail(phone, project, size, corners, roi):
    if roi is None or len(roi)!=4 or min(roi[2]-roi[0],roi[3]-roi[1]) < 8:
        raise ValueError("select a fixed text region of at least 8x8 pixels")
    frame = initial = phone.photo()
    scores = []
    winner = reference = None
    best = 0.
    for i in range(3):
        if i:
            candidate = phone.photo(focus=points[i-1])
            if (candidate.guard != initial.guard or candidate.frame_id <= frame.frame_id
                    or candidate.time_ms <= frame.time_ms or candidate.zoom != initial.zoom
                    or candidate.preview_zoom != initial.preview_zoom
                    or candidate.image.size != initial.image.size):
                raise Stop("view_changed")
            frame = candidate
        area = project(frame, roi)
        if i == 0:
            bounds = corners or frame.corners
            points = [_focus_point(frame, bounds, size, box)
                      for box in (roi,(0,0,*size))]
        thumb = area.convert("L").resize((48,12),Image.Resampling.BOX)
        if reference is None:
            reference = thumb
        else:
            difference = ImageChops.difference(thumb, reference)
            if mean(difference.tobytes()) > 8 or difference.getextrema()[1] > 62:
                raise Stop("detail_changed")
        score = edge_score(area)
        scores.append({"frame": frame.frame_id, "focus": None if not i else points[i-1],
                       "focused": frame.focused, "edge": score})
        if frame.focused is True and score > best:
            best, winner = score, (area,frame.frame_id)
    if winner is None:
        raise Stop("no_clear_detail")
    area,ident = winner
    return area, dict(zoom=initial.zoom, preview_zoom=initial.preview_zoom, near_edge=initial.near_edge,
                      photo_size=initial.image.size, selected=ident, samples=scores)
