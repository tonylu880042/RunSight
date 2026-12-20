import sys,json,collections
groups=collections.defaultdict(list)
for line in open(sys.argv[1]):
    if line.startswith('C '):
        _,n,pos,part=line.split()
    if line.startswith('M ') and part in ['A','C']:
        _,t,_,p=line.split(' ',3)
        groups[n,pos,part].append((int(t),json.loads(p)))
out=[]
for n,pos,part,start,count in [
    ('2594','back_left','A',27,60),
    ('2592','left','A',14,40),
    ('2598','back_left','A',90,60),
    ('2599','back_left','A',22,60),
    ('2595','front_left','C',24,80),
]:
    rows=groups[n,pos,part][start:start+count]
    assert len(rows)==count
    for t,p in rows:
        assert p['runner_lock']=='locked' and not p['camera_mismatch']
        out.append(dict(clip=n,ms=t,p=p))
    print(n,rows[0][0],rows[-1][0],min(p['metric_confidence']['cadence_spm'] for t,p in rows),min(p['confidence'] for t,p in rows))
assert len(out)==300
with open(sys.argv[2],'w') as f: json.dump(out,f)
