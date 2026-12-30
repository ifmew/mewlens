"""Build the 0.15.1 density report from verified synthetic Android and JVM captures only."""
import csv
import hashlib
import json
import math
import shutil
import statistics as stats
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LOG = ROOT / "build/capture-avd"
DESKTOP = ROOT / "build/density"
OUT = ROOT / "dist/capture-0.15.1"
APK = ROOT / "dist/小爪机-0.15.1.apk"
FILES, IDEAL, BASELINE, TARGET = 7796, 36161, 90000000, 900000
FIELDS = ("tag rows hz delay index file lines pages sampled repairs reused open_ms jpeg_ms pre_ms "
          "first_ms last_ms app_ms wall_ms bytes").split()


def write(name, data):
    with (OUT / name).open('w', encoding='utf-8-sig', newline='') as stream:
        writer = csv.DictWriter(stream, data[0].keys())
        writer.writeheader()
        writer.writerows(data)


def p95(values):
    return sorted(values)[math.ceil(len(values)*.95)-1]


def pages(lines, rows, warm=True):
    # Three lines per tick, at most 16 ticks. The first cold movement is one tick.
    stride = min(16, (rows - math.ceil(rows/8))//3) * 3
    remaining = max(0, lines-rows)
    probe = int(remaining>0 and not warm)
    return 1 + probe + math.ceil(max(0, remaining-3*probe)/stride)


def load_android():
    batches, verified = defaultdict(list), {}
    for group in ['legacy', 'all', 'long', 'delay', 'large']:
        raw = (LOG / f'{group}-density.log').read_text(encoding='utf-8-sig')
        assert 'CAPTURE PASS' in raw and 'INSTRUMENTATION_CODE: -1' in raw
        for line in raw.splitlines():
            if line.startswith('VERIFIED '):
                key, rows, count, wall, verification = line[9:].split(',')
                verified[key, int(rows)] = int(count), int(wall), int(verification)
            if not line.startswith('DENSITY '):
                continue
            parts = line[8:].split(',')
            assert len(parts)==len(FIELDS)
            item = {k: v if k in ('tag','file') else int(v) for k,v in zip(FIELDS,parts)}
            key = item['tag'], item['rows']
            assert item['index']==len(batches[key])
            assert item['sampled']>=item['pages']*2 and item['repairs']==0
            assert item['pages']==pages(item['lines'],item['rows'],item['reused']), item
            assert item['wall_ms']>=item['app_ms']+item['pre_ms']
            if not item['tag'].startswith('old'):
                assert 0<=item['first_ms']<=item['last_ms']<=item['app_ms']
            batches[key].append(item)
    base = [(r['file'],r['lines']) for r in batches['base',30]]
    assert len(base)==len(set(base))==50
    assert len(batches)==len(verified)==14
    results = {}
    for key, batch in batches.items():
        tag, rows = key
        count, wall, check_ms = verified[key]
        assert count==len(batch)==(20 if tag in ('long','bigLong') else 50)
        if tag in ('long','bigLong'):
            assert all(r['lines']==1000 for r in batch)
        else:
            assert base==[(r['file'],r['lines']) for r in batch]
        def col(k):
            return [r[k] for r in batch]
        assert sum(col('wall_ms'))==wall
        total_pages = sum(col('pages'))
        info = dict(tag=tag, rows=rows, font_px=14 if tag.startswith('big') else round((900//rows)*2/3), hz=batch[0]['hz'], delay_ms=batch[0]['delay'], files=count,
                    lines=sum(col('lines')), pages=total_pages, sampled=sum(col('sampled')),
                    reused=sum(col('reused')), repairs=sum(col('repairs')), wall_ms=wall,
                    app_ms=sum(col('app_ms')), verify_ms=check_ms, bytes=sum(col('bytes')),
                    median_ms=stats.median(col('wall_ms')), p95_ms=p95(col('wall_ms')),
                    app_median_ms=stats.median(col('app_ms')), app_p95_ms=p95(col('app_ms')),
                    lines_per_s=round(sum(col('lines'))*1000/wall,2))
        if not tag.startswith('old'):
            boundaries = [r['pre_ms']+r['first_ms'] for r in batch]
            steps = [r['last_ms']-r['first_ms'] for r in batch]
            tails = [r['wall_ms']-r['pre_ms']-r['last_ms'] for r in batch]
            assert wall==sum(boundaries)+sum(steps)+sum(tails)
            info.update(start_ms=boundaries[0], pre_avg_ms=stats.mean(col('pre_ms')[1:]),
                        switch_avg_ms=stats.mean(boundaries[1:]), switch_p50_ms=stats.median(boundaries[1:]),
                        switch_p95_ms=p95(boundaries[1:]), tail_avg_ms=stats.mean(tails),
                        step_avg_ms=sum(steps)/(total_pages-count), first_avg_ms=stats.mean(col('first_ms')),
                        app_seal_avg_ms=stats.mean(col('app_ms'))-stats.mean(col('last_ms')),
                        ideal_pages=sum(pages(n,rows) for n in col('lines')))
        results[f'{tag}-{rows}']=info
    write('android.csv', [r for batch in batches.values() for r in batch])
    keys = list(dict.fromkeys(k for summary in results.values() for k in summary))
    write('batches.csv', [{k: r.get(k,'') for k in keys} for r in results.values()])
    return results

def distance(a,b):
    prev=list(range(len(b)+1))
    for i,left in enumerate(a,1):
        row=[i]
        for j,right in enumerate(b,1):
            row.append(min(prev[j]+1,row[-1]+1,prev[j-1]+(left!=right)))
        prev=row
    return prev[-1]


def quality():
    panels = defaultdict(list)
    for filename, expected in [('quality.csv',216),('holdout.csv',4)]:
        with (DESKTOP / filename).open(encoding='utf-8-sig') as f:
            rows = list(csv.DictReader(f))
        assert len(rows)==expected
        for r in rows:
            n = int(r['lines'])
            assert 0<=int(r['covered'])<=n
            if r['result']=='pass':
                assert int(r['covered'])==n and int(r['errors'])==int(r['uncertain'])==0
                assert r['phase']=='complete' and int(r['padding'])>=1
            panels[f"{n}-{r['usable']}-{r['rows']}-{r['layout']}-{r['level']}"].append(r)
        shutil.copyfile(DESKTOP / filename,OUT / filename)
    grid = {}
    for key, cells in panels.items():
        assert len(cells)==4 and len({(c['font'],c['theme']) for c in cells})==4
        grid[key] = dict(passed=sum(r['result']=='pass' for r in cells),
                         complete=sum(r['phase']=='complete' for r in cells),
                         pitch=int(cells[0]['pitch']), size=int(cells[0]['font_px']),
                         probes=sum(int(r['probes']) for r in cells),
                         uncertain=sum(int(r['uncertain']) for r in cells),
                         errors=sum(int(r['errors']) for r in cells))
    text = []
    for sample in json.loads((DESKTOP/'ocr.json').read_text(encoding='utf-8-sig')):
        stem = sample['crop']
        expected = (DESKTOP/(stem+'.txt')).read_text(encoding='utf-8')
        got = '\n'.join(sample['lines'])
        truth = ''.join(expected.split())
        changes=distance(truth,''.join(got.split()))
        text.append(dict(sample=stem,language=sample['language'],chars=len(truth),edits=changes,
                         accuracy=round(100*(1-changes/len(truth)),3),expected=expected,recognized=got))
        shutil.copyfile(DESKTOP/(stem+'.png'),OUT/(stem+'.png'))
    assert len(text)>=12 and {r['sample'] for r in text}>={'ocr-48-large-0','ocr-48-large-1'}
    write('ocr.csv',text)
    for path in DESKTOP.glob('strip-*-*-*.png'):
        shutil.copyfile(path, OUT/path.name)
    return grid, [{k:v for k,v in row.items() if k not in ('expected','recognized')} for row in text]


def readback():
    with (DESKTOP/'readback.csv').open(encoding='utf-8-sig') as f:
        trials = list(csv.DictReader(f))
    assert len(trials)==len({t['id'] for t in trials})==20
    for filename in ('GridSample.java','stress.txt'):
        shutil.copyfile(DESKTOP/filename,OUT/filename)
    for t in trials:
        stress=t['id'].startswith('stress-')
        original=(OUT/('stress.txt' if stress else 'GridSample.java')).read_text(encoding='ascii').splitlines()
        filename='decoded-'+t['id']+'.txt'
        decoded=(DESKTOP/filename).read_text(encoding='ascii').splitlines()
        assert len(original)==len(decoded)==int(t['covered'])
        assert sum(left==right for left,right in zip(original,decoded))==int(t['exact'])
        t['characters']=sum(map(len,original))
        t['edits']=sum(distance(a,b) for a,b in zip(original,decoded) if a!=b)
        if '-large-' in t['id']:
            assert decoded==original and int(t['uncertain'])==0 and int(t['repairs'])==0
        shutil.copyfile(DESKTOP/filename,OUT/filename)
    write('readback.csv',trials)
    return trials


def extrapolate(row):
    # Only the number of *additional* screens depends on the mixed-folder sample.
    # The plan supplies the 48/6 ideal count. With a cold one-tick probe, a multi-
    # screen file needs at most one extra frame; 1,209 already fit within 30 lines.
    extra = round((row['pages']-row['ideal_pages'])*FILES/row['files'])
    assert 0<=extra<=FILES-1209
    def estimate(frames,delay):
        startup = row['start_ms']
        switch = (FILES-1)*(row['switch_avg_ms']+delay)
        scroll = (frames-FILES)*row['step_avg_ms']
        tail = FILES*row['tail_avg_ms']
        total = startup+switch+scroll+tail
        return dict(extra_ms=delay,pages=frames,first_s=startup/1000,switch_s=switch/1000,
                    moves_s=scroll/1000,tail_s=tail/1000,minutes=total/60000,
                    speedup=BASELINE/total,gap=total/TARGET)
    scenarios = [estimate(IDEAL+delta,delay) for delay in (0,20,50,100,250,500,1000,5000)
                 for delta in (0,extra,FILES-1209)]
    write('budget.csv',scenarios)
    return dict(extra_pages=extra,scenarios=scenarios)


def main():
    assert __debug__
    OUT.mkdir(exist_ok=True)
    apphash = hashlib.sha256(APK.read_bytes()).hexdigest()
    assert APK.with_suffix('.apk.sha256').read_text(encoding='utf-8').strip()==apphash+'  '+APK.name
    batches = load_android()
    grid, ocr = quality()
    data = dict(apk_sha256=apphash, batches=batches, grid=grid, ocr=ocr, readback=readback(),
                budget=extrapolate(batches['big-48']), files=FILES, ideal=IDEAL,
                baseline_ms=BASELINE, target_ms=TARGET)
    (OUT/'report.json').write_text(json.dumps(data,ensure_ascii=False,indent=2), encoding='utf-8')
    template = Path(__file__).with_name('density.html').read_text(encoding='utf-8')
    assert template.count('/*REPORT*/')==1
    (OUT/'index.html').write_text(template.replace('/*REPORT*/',json.dumps(data,ensure_ascii=False)),encoding='utf-8')
    print(f"Verified {len(batches)} Android batches, {len(grid)*4} image cases, {len(ocr)} OCR crops.")


if __name__=='__main__':
    main()
