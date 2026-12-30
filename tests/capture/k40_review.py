"""Make a local-only viewer from K40Replay tiles, their indices and the raw bench logs."""
import csv
import hashlib
import json
from pathlib import Path
import re
import struct
import sys


def read_sample(root, batch, project, count, scale):
    name = project + ("-4k" if scale == 2 else "")
    folder = root / name
    tile = folder / "lines-1.png"
    data = tile.read_bytes()
    width, height = struct.unpack(">II", data[16:24])
    if data[:8] != b"\x89PNG\r\n\x1a\n" or height != count * 16 * scale:
        raise ValueError(f"Unexpected tile {name}")
    with (folder / "rows.csv").open(encoding="utf-8", newline="") as handle:
        rows = list(csv.DictReader(handle))
    if len(rows) != count:
        raise ValueError("Incomplete index")
    frames = []
    for i, row in enumerate(rows):
        photo = row["photo"]
        if (not re.fullmatch(r"[0-9]+-[A-Za-z0-9_-]+\.jpg", photo) or not (batch / photo).is_file()
                or int(row["manual_line"]) != i + 1 or int(row["output_top"]) != i * 16 * scale):
            raise ValueError(f"Invalid provenance at line {i + 1}")
        frames.append([photo, float(row["source_gutter_y"])])
    return dict(dir=name, width=width, height=height, frames=frames,
                sha256=hashlib.sha256(data).hexdigest())


def render(batch, root=None):
    if root is None:
        root = batch.with_name(batch.name + "-review")
    results = [json.loads(p.read_text(encoding="utf-8"))
               for p in batch.parent.glob(batch.name + "-*-result.json")]
    files = {}
    for result in results:
        key = result["project"]
        identity = (result["expected_file"], result["expected_lines"])
        if not re.fullmatch(r"[A-Za-z0-9_-]+", key) or files.setdefault(key, identity) != identity:
            raise ValueError("One file per project is required for this bench")
    if not files:
        raise ValueError("No capture results")
    samples = []
    for project, (filename, count) in sorted(files.items()):
        layers = [read_sample(root, batch, project, count, scale) for scale in (1, 2)]
        samples.append(dict(project=project, filename=filename, count=count, layers=layers))
    template = Path(__file__).with_name("viewer.html").read_text(encoding="utf-8")
    prefix = template.split("<title>", 1)[0]
    style = template.split("<style>", 1)[1].split("</style>", 1)[0]
    source = json.dumps(samples, ensure_ascii=False).replace("<", r"\u003c")
    (root / "index.html").write_text(prefix + "<style>" + style + VIEW.replace("__DATA__", source),
                                    encoding="utf-8")
    sums = [f"{layer['sha256']}  {layer['dir']}/lines-1.png"
            for sample in samples for layer in sample["layers"]]
    (root / "tiles.sha256").write_text("\n".join(sums) + "\n", encoding="utf-8")


VIEW = """
header {padding-bottom:10px}
h1 {overflow-wrap:anywhere}
#switch {margin:12px 0 18px; gap:8px}
button[aria-pressed="true"] {border-color:var(--accent); color:var(--accent)}
#pages {margin:auto; width:var(--width)}
#pages.fit {width:min(100%,var(--width))}
#view {height:clamp(340px,65vh,1120px)}
#marker {left:0}
#source {font-size:14px; overflow-wrap:anywhere}
</style>
<title>小爪机 · K40 实拍核对</title>
<main>
<header>
<div><h1 id="title"></h1><p id="detail"></p></div>
<nav><a id="png">整张 PNG</a><a id="csv">行号索引</a><a href="tiles.sha256">SHA-256</a></nav>
</header>
<nav id="switch" aria-label="项目和照片分辨率">
<button id="res">查看 4K</button>
</nav>
<section>
<form id="controls">
<label>行号<input type="number" id="line" min="1" required value="1"></label>
<button type="submit">定位</button>
<button type="button" id="previous">上一行</button><button type="button" id="next">下一行</button>
<button type="button" id="zoom">适应宽度</button>
</form>
<output id="source" aria-live="polite"></output>
</section>
<div id="view" tabindex="0" aria-label="实拍长图，可滚动或点选行">
<div id="pages"><div id="marker"></div><img id="photo" alt="编辑区实拍长图"></div>
</div>
<small>行号来自人工核对，包含末尾空行。点击图中任意一行查看原图文件名和行号中心的纵坐标。切换分辨率时保留行号。手机端自动采集未完成，正文未经逐字校验。</small>
</main>
<script>
'use strict';
const samples = __DATA__;
const id = name => document.getElementById(name);
const view = id('view'), pages = id('pages'), number = id('line');
let file = 0, layer = 0;
function select(value, center=true) {
    const sample = samples[file], frames = sample.layers[layer].frames;
    const n = Math.max(1, Math.min(sample.count, Math.round(value)||1));
    number.value = n;
    const [photo,y] = frames[n-1];
    id('source').textContent = '第 '+n+' 行　·　'+photo+'　·　原图 Y = '+y+' px';
    id('marker').style.top = 100*(n-1)/sample.count+'%';
    id('marker').style.height = 100/sample.count+'%';
    if (center) view.scrollTop = pages.clientHeight*(n-.5)/sample.count-view.clientHeight*.45;
}
function show(n) {
    const sample = samples[file], media = sample.layers[layer];
    number.max = sample.count;
    id('title').textContent = sample.filename;
    id('detail').textContent = 'K40 实拍　·　'+(layer?'4K':'1080p')+'　·　手动翻页，离线拼接　·　'+sample.count+' 行';
    id('res').textContent = layer?'查看 1080p':'查看 4K';
    samples.forEach((item,i)=>id('file'+i).setAttribute('aria-pressed',String(i===file)));
    id('csv').href = media.dir+'/rows.csv';
    id('png').href = media.dir+'/lines-1.png';
    pages.style.setProperty('--width',media.width+'px');
    const img = id('photo');
    img.width = media.width;
    img.height = media.height;
    img.src = id('png').href;
    view.scrollLeft = 0;
    select(n);
}
samples.forEach((item,i)=>{
    const button = document.createElement('button');
    button.id = 'file'+i;
    button.textContent = item.project;
    button.onclick = ()=>{file=i; show(1)};
    id('switch').insertBefore(button,id('res'));
});
id('res').onclick = ()=>{layer=1-layer; show(+number.value)};
id('next').onclick = ()=>select(+number.value+1);
id('previous').onclick = ()=>select(+number.value-1);
id('controls').onsubmit = e=>{e.preventDefault(); select(+number.value)};
id('zoom').onclick = e=>{
    e.currentTarget.textContent = pages.classList.toggle('fit')?'原始尺寸':'适应宽度';
    select(+number.value);
};
pages.onclick = e=>select(1+Math.floor((e.clientY-pages.getBoundingClientRect().top)*
                                      samples[file].count/pages.clientHeight),false);
show(1);
</script>
</html>
"""


if __name__ == "__main__":
    if len(sys.argv) not in (2, 3):
        sys.exit("Usage: k40_review.py PhotoDirectory [ReplayDirectory]")
    render(*map(Path, sys.argv[1:]))
