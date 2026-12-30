"""Merge verified Android batches and deterministic desktop replay traces. Run offline."""
import csv
import hashlib
import json
import math
import shutil
import statistics as stats
from collections import defaultdict
from pathlib import Path
from density import FIELDS, pages, p95

ROOT=Path(__file__).resolve().parents[2]
LOG=ROOT/'build/capture-avd'
DESK=ROOT/'build/cadence-final'
OUT=ROOT/'dist/capture-0.15.2'
APK=ROOT/'dist/小爪机-0.15.2.apk'
N=7796
TARGET=900000
BASE=90000000
FACTOR=(1395071+N)/(7430+50)


def write(filename,rows):
    with (OUT/filename).open('w',encoding='utf-8-sig',newline='') as dst:
        writer=csv.DictWriter(dst,fieldnames=list(rows[0].keys()))
        writer.writeheader()
        writer.writerows(rows)


def read(file):
    with file.open(encoding='utf-8-sig') as stream:
        return list(csv.DictReader(stream))


def android():
    batches=defaultdict(list)
    raw=(LOG/'cadence-density.log').read_text(encoding='utf-8-sig')
    assert 'CAPTURE PASS' in raw and 'INSTRUMENTATION_CODE: -1' in raw
    verified={}
    for s in raw.splitlines():
        if s.startswith('VERIFIED '):
            key,rows,count,wall,validation=s[9:].split(',')
            assert int(rows)==48
            verified[key]=(int(count),int(wall),int(validation))
        if not s.startswith('DENSITY '):
            continue
        parts=s[8:].split(',')
        assert len(parts)==len(FIELDS)
        v={k:z if k in ('tag','file') else int(z) for k,z in zip(FIELDS,parts)}
        key=v['tag']
        v['fps']=30 if key.endswith('30') else 60
        v['proof']=int(key.startswith('bigFast'))
        assert v['index']==len(batches[key]) and v['hz']==30 and v['rows']==48
        assert pages(v['lines'],48,v['reused'])==v['pages']
        assert 0<v['first_ms']<=v['last_ms']<=v['app_ms']<=v['wall_ms']-v['pre_ms']
        assert not v['repairs'] and v['sampled']+v['proof']==2*v['pages']
        v['first_ready_ms']=v['pre_ms']+v['first_ms']
        v['after_first_ms']=v['last_ms']-v['first_ms']
        v['finish_ms']=v['wall_ms']-v['pre_ms']-v['last_ms']
        batches[key].append(v)
    data={}
    assert len(batches)==len(verified)==6
    for key,group in batches.items():
        total,wall,validation=verified[key]
        def col(name):
            return [v[name] for v in group]
        assert len(group)==total and sum(col('wall_ms'))==wall
        assert total==(20 if key=='bigFastLong' else 50)
        if total==50:
            assert [(r['file'],r['lines']) for r in group]==[(r['file'],r['lines']) for r in batches['bigDual30']]
            assert sum(col('lines'))==7430
        first=col('first_ready_ms')
        switch=stats.mean(first[1:])
        step=sum(col('after_first_ms'))/(sum(col('pages'))-total)
        tail=stats.mean(col('finish_ms'))
        assert math.isclose(wall,first[0]+switch*(total-1)+step*(sum(col('pages'))-total)+tail*total)
        count=36161+round((sum(col('pages'))-sum(pages(n,48) for n in col('lines')))*N/total)
        full=first[0]+switch*(N-1)+step*(count-N)+tail*N
        rec=dict(key=key,files=total,lines=sum(col('lines')),fps=group[0]['fps'],pages=sum(col('pages')),
                 samples=sum(col('sampled')),reused_reference=sum(col('proof')),repairs=sum(col('repairs')),
                 wall_ms=wall,median_ms=stats.median(col('wall_ms')),p95_ms=p95(col('wall_ms')),check_ms=validation,
                 start_ms=first[0],switch_ms=switch,switch_median_ms=stats.median(first[1:]),switch_p95_ms=p95(first[1:]),
                 step_ms=step,tail_ms=tail,plans=count if total==50 else None,
                 minutes=full/60000 if total==50 else None,speed=BASE/full if total==50 else None)
        data[key]=rec
    write('android.csv',[r for g in batches.values() for r in g])
    write('batches.csv',list(data.values()))
    return data


def simulate(events,reported,fps,delay,slots,lanes):
    """Virtual time only. A display can advance after a verified page and the specified feedback delay.
    A page crossing two tile boundaries reserves both writers. Flush on every ten-file group.
    """
    frame=1000/fps
    pending=[]
    end=[0.0]*lanes
    start=0
    ready=0
    part=None
    used=0
    covered=0
    last=0
    idle=[]
    # A cooperative presenter can prepare the next ten-file block after launching this
    # one. Reserve time only between completed gate/feedback and the next exposure.
    # Exclude output worker time from the available resources by using separate writers.
    for v in events:
        if part!=v['block']:
            part=v['block']
            start=max(end+[ready])
            ready=start+frame
            covered=0
            pending.clear()
            idle.append(0.0)
        # A full write queue applies backpressure before another exposure can be taken.
        pending=[x for x in pending if x>ready]
        if len(pending)>=slots:
            ready=max(ready,min(pending))
        acq=start+math.ceil((ready-start)/frame-1e-8)*frame
        idle[-1]+=max(0,acq-ready)
        stop=acq+(v['render_ns']+v['gate_ns'])/1e6
        cost=v['encode_ns']/1e6
        used+=(v['render_ns']+v['gate_ns']+v['encode_ns'])/1e6
        last=stop
        ready=stop
        if not v['accepted']:
            assert not cost
            continue
        ready+=delay
        to=v['first']+47
        assert 0<to-covered<=48
        touched={covered//240%lanes, (to-1)//240%lanes}
        finish=max([stop]+[end[i] for i in touched])+cost
        for i in touched:
            end[i]=finish
        pending.append(finish)
        covered=to
    overhead=max(0,reported['capture_ms']-used)
    span=reported['prep_ms']+max(last,max(end))+overhead
    # Only aggregate preparation and the first-block cost were measured. For any
    # distribution across the remaining groups, sum(min(cost[i+1],idle[i])) is at
    # least min(total remaining cost,min(idle)). Count just that much. No free setup.
    assert len(idle)==5
    hidden=min(reported['prep_ms']-reported['first_prep_ms'],min(idle[:-1]))
    prefetched=(span-hidden)*FACTOR
    return dict(fps=fps,feedback_ms=delay,slots=slots,writers=lanes,sample_ms=span,
                min_idle_ms=min(idle[:-1]),overlap_ms=hidden,prefetch_min=prefetched/60000,
                prefetch_speed=BASE/prefetched,prefetch_slack_s=(TARGET-prefetched)/1000,
                minutes=span*FACTOR/60000,speed=BASE/(span*FACTOR),slack_s=(TARGET-span*FACTOR)/1000)


def stream():
    trials=[]
    plans=[]
    logs=[]
    sources=[]
    settings=[(30,5,4,2),(60,0,1,1),(60,5,1,1),(60,5,4,1),(60,5,4,2),
              (60,0,4,2),(60,8,4,2),(60,12,4,2),(60,20,4,2)]
    for i in (1,2,3):
        folder=DESK/str(i)
        groups=defaultdict(list)
        for v in read(folder/'timing.csv'):
            data={k:(s if k=='mode' else s=='true' if k=='accepted' else int(s)) for k,s in v.items()}
            data['run']=i
            groups[v['mode']].append(data)
            logs.append(data)
        for v in read(folder/'exposures.csv'):
            sources.append(dict(run=i,**v))
        for line in read(folder/'stream.csv'):
            r={k:(v if k=='mode' else float(v) if k.endswith('_ms') else int(v)) for k,v in line.items()}
            r['run']=i
            events=groups[r['mode']]
            assert len(events)==r['exposures'] and sum(e['accepted'] for e in events)==r['pages']==181
            assert (r['lines'],r['files'])==(7430,50)
            assert r['damaged']==r['recovered']+r['missed']
            for field in ('render','gate','encode'):
                r[field+'_ms']=sum(e[field+'_ns'] for e in events)/1e6
            r['fallbacks']=sum(e['full_ocr'] for e in events)
            trials.append(r)
            if r['mode'].startswith('risk'):
                assert r['missed'] and r['bad_lines']
                continue
            assert r['missed']==r['bad_lines']==0
            for config in settings:
                plans.append(dict(run=i,mode=r['mode'],**simulate(events,r,*config)))
    assert len(trials)==9
    write('stream.csv',trials)
    write('timing.csv',logs)
    write('exposures.csv',sources)
    write('projections.csv',plans)
    shutil.copyfile(DESK/'1/sample.png',OUT/'sample.png')
    return trials,plans

def main():
    assert __debug__
    OUT.mkdir(exist_ok=True)
    digest=hashlib.sha256(APK.read_bytes()).hexdigest()
    assert APK.with_suffix('.apk.sha256').read_text(encoding='utf-8').strip()==digest+'  '+APK.name
    for name,flag in [('wire','REFERENCE PASS'),('fault','FAULTS PASS')]:
        log=(LOG/f'{name}-0152.log').read_text(encoding='utf-8-sig')
        assert flag in log and 'CAPTURE PASS' in log and 'INSTRUMENTATION_CODE: -1' in log
    batches=android()
    trials,budget=stream()
    for folder,filename in (('cadence-camera','camera.csv'),('cadence-holdout','holdout.csv')):
        path=ROOT/'build'/folder/filename
        source=read(path)
        assert len(source)==4
        if filename=='camera.csv':
            assert all(r['covered']=='1000' and r['phase']=='complete' for r in source[:3])
            assert source[3]['phase']=='partial'
        else:
            assert all(r['result']=='pass' and r['covered']=='1000' and r['errors']=='0' for r in source)
        shutil.copyfile(path,OUT/filename)
    data=dict(apk=digest,batches=batches,trials=trials,budget=budget)
    (OUT/'report.json').write_text(json.dumps(data,indent=2),encoding='utf-8')
    template=Path(__file__).with_name('cadence.html')
    body=template.read_text(encoding='utf-8')
    assert body.count('/*DATA*/')==1
    (OUT/'index.html').write_text(body.replace('/*DATA*/',json.dumps(data)),encoding='utf-8')
    for k,v in batches.items():
        print(k,*(round(v[p],2) if v[p] is not None else '-' for p in ['wall_ms','median_ms','p95_ms','switch_ms','switch_median_ms','switch_p95_ms','step_ms','tail_ms','minutes','speed']))
    for mode in ('dual-0-fault','checked-0-clean','checked-0-fault','checked-1-fault'):
        cases=defaultdict(list)
        for row in budget:
            if row['mode']==mode:
                cases[(row['fps'],row['feedback_ms'],row['slots'],row['writers'])].append(row['minutes'])
        for k,results in cases.items():
            if k==(60,5,4,2) or mode=='checked-1-fault':
                print(mode,k,[round(x,2) for x in results],round(1500/stats.median(results),2))
    print('Release, Android, trace and virtual schedules validated.')


if __name__=='__main__':
    main()
