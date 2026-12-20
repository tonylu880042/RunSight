"""Offline V3 motion bake. Uses the unfiltered Halpe26 log from the same five takes."""
from pathlib import Path
import sys,json,itertools
import numpy as np

# Frame offsets from each excerpt, hand reviewed against five-frame strips of
# the original MOVs. Approximate first contact, not force plate measurements.
# Entries include some neighboring contacts for interpolation at the cuts.
contacts={
 '2594':('R',[0,9,17,26,34,43,51,60,68,77,85,94,103,112,120,129,138,146,155,164,172,181]),
 '2592':('R',[4,13,21,30,38,47,55,64,73,82,90,99,108,117]),
 '2598':('L',[0,9,18,27,35,44,53,62,70,79,88,97,105,114,122,131,140,148,157,165,174]),
 '2599':('L',[-2,7,16,25,34,43,52,61,71,80,89,98,107,116,125,134,143,152,161,170,179]),
 '2595':('L',[3,11,20,29,38,47,56,65,73,82,91,100,109,117,126,135,144,152,161,170,179,187,196,205,214,222,231,240])
}
def bake(root,rows):
    n=rows[0]['clip']
    count=len(rows)*3
    start=rows[0]['ms']
    raw=[v for line in (root/(n+'.err')).read_text().splitlines()
         if (v:=line.split()) and start<=int(v[0])<start+count*1000/30-2]
    assert len(raw)==count and all(len(v)==87 for v in raw)
    x=np.asarray([v[9:] for v in raw],float).reshape(-1,26,3)
    lock=np.array([v[1]=='locked' for v in raw])
    at=np.arange(count)
    first,frames=contacts[n]
    times=np.array(frames)
    assert all((np.diff(times)>=7)&(np.diff(times)<=10))
    extra=np.median(np.diff(times))
    phase=np.interp(at,[times[0]-extra,*times,times[-1]+extra],
        (np.arange(-1,len(times)+1)+(first=='L'))*.5)
    # Reject missing / weak / off-image joints before smoothing. Use the
    # contact-based prior in gaps, never extend a limb from a lost track.
    def feature(a,b,axis=0,minimum=10):
        vals=x[:,a,axis]-x[:,b,axis]
        pts=x[:,[a,b]]
        ok=lock & (pts[:,:,2].min(axis=1)>.43) & (pts[:,:,0].min(axis=1)>=0) & (pts[:,:,0].max(axis=1)<720) & (pts[:,:,1].min(axis=1)>=0) & (pts[:,:,1].max(axis=1)<1280)
        if ok.sum()<8:return np.zeros(count),np.zeros(count)
        z=np.interp(at,at[ok],vals[ok])
        base=np.convolve(np.pad(z,9,mode='edge'),np.ones(19)/19,'valid')
        residual=z-base
        amp=max(minimum,np.percentile(abs(residual[ok]),90))
        def filt(y):return np.convolve(np.pad(y,2,mode='edge'),[.06,.24,.40,.24,.06],'valid')
        return np.clip(filt(residual/amp),-1,1),filt(ok.astype(float))
    def mix(track,prior,gain):
        z,w=track
        return prior+gain*w*(z-prior)
    cyc=phase*2*np.pi
    elbow=feature(8,7,minimum=42)
    wrist=feature(10,9,minimum=55)
    arm=mix(elbow,np.cos(cyc+.43),.73)
    hand=mix(wrist,arm,.52)
    yaw=mix(feature(11,12,minimum=23),np.cos(cyc+.57),.52)
    knee=mix(feature(13,14,minimum=50),np.cos(cyc+.58),.62)
    ankle=mix(feature(15,16,minimum=110),np.cos(cyc+.48),.55)
    up=mix(feature(15,16,1,85),np.cos(cyc-.45),.58)
    # A small measured range of wrist travel indicates a possible rail hold.
    span=np.percentile(x[lock,9:11,0],90,axis=0)-np.percentile(x[lock,9:11,0],10,axis=0)
    torso=np.median(x[:,11:13,1]-x[:,5:7,1])
    hold=float(max(span)<.22*torso)
    print(n,len(raw),lock.sum(),span.round(),round(torso),hold, sum(0<=t<count for t in times))
    return np.column_stack([phase%1,arm,hand,yaw,knee,ankle,up,np.full(count,hold)])
if __name__=='__main__':
    src=Path(sys.argv[1]);assets=Path(sys.argv[2])
    rows=json.loads((assets/'motion.json').read_text())
    tracks=np.concatenate([bake(src,list(group)) for _,group in itertools.groupby(rows,key=lambda r:r['clip'])])
    assert tracks.shape==(900,8) and np.isfinite(tracks).all()
    tracks.astype('>f4').tofile(assets/'joint-track.bin')
