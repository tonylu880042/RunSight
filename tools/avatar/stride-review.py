"""English plates for matched before/after screen recordings at 1280 x 800."""
from pathlib import Path
import sys
out = Path(sys.argv[1])
for name, heading, cadence, before, after, cue in [
    ('walk','Brisk walk',132,'Short steps and flat contact','Heel strike and toe-off','Watch the heel touch first, then lift as weight shifts toward the toes.'),
    ('jog','Slow jog',148,'Lower clearance during swing','A distinct flight phase','Watch the gap under both shoes between push-off and the next landing.'),
]:
    cards = ''.join(f"""<article><header><b>{version}</b><span>{caption}</span></header>
    <aside>FOOT DETAIL &nbsp; / &nbsp; 1.6×</aside></article>""" for version,caption in [('Before',before),('After',after)])
    out.joinpath(name+'.html').write_text(f"""<!doctype html><html lang="en"><meta charset="utf-8">
<style>
*{{box-sizing:border-box}}body{{margin:0;color:#f4f6fa;background:#0d1013;font:20px Arial,sans-serif;padding:42px 40px}}
nav,header,main,footer{{display:flex;justify-content:space-between;align-items:center}}
nav,aside,footer b{{color:#a4b3c6;letter-spacing:2px;font-weight:700;font-size:14px}}
nav b, em, article+article b{{color:#43dfcc;font-style:normal}}
h1{{font-size:43px;letter-spacing:-1px;margin:19px 0 30px}}h1 span{{color:#a4b3c6;font-size:28px;letter-spacing:0;font-weight:400}}
article{{border:1px solid #343a40;background:#1a1d21;border-radius:20px;width:588px;height:526px;position:relative}}
header{{margin:0 26px;height:85px;border-bottom:1px solid #363b42}}
header b{{font-size:27px}}header span{{font-size:18px;color:#ced7e1}}
aside{{position:absolute;top:190px;left:245px;font-size:12px}}
footer{{margin-top:28px;font-size:19px}}footer b{{letter-spacing:1.3px}}
</style><nav><b>RUNSIGHT &nbsp; / &nbsp; AVATAR REVIEW</b>SIMULATED GAIT &nbsp; · &nbsp; HALF SPEED</nav>
<h1>{heading} &nbsp; <em>5.5 km/h</em> &nbsp; <span> / &nbsp; {cadence} spm</span></h1>
<main>{cards}</main><footer>{cue}<b>IDENTICAL INPUTS</b></footer></html>""")
