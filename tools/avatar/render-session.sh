set -eu
dir="$1"
offset="$2"
export LC_ALL=C
video=(-c:v libx264 -crf 17 -pix_fmt yuv420p -preset veryfast -movflags +faststart)
ffmpeg -y -loglevel error -ss "$offset" -i raw.mp4 -i cue111000.wav -i cue156000.wav -filter_complex '[0:v]fps=30,setsar=1[v];[1:a]adelay=111075:all=1[a];[2:a]adelay=156075:all=1[b];[a][b]amix=inputs=2:normalize=0,apad,aresample=48000[out]' -map '[v]' -map '[out]' -t 171 -c:a aac -b:a 128k "${video[@]}" "$dir/RunSight-Full.mp4"
ffmpeg -y -loglevel error -loop 1 -framerate 30 -i bg.png -ss 8.5 -t 7.1 -i "$dir/RunSight-Full.mp4" -ss 98 -t 7.1 -i "$dir/RunSight-Full.mp4" -f lavfi -i anullsrc=r=48000:cl=mono -filter_complex '[1:v]crop=210:374:756:154,scale=232:414[l];[2:v]crop=210:374:756:154,scale=232:414[r];[0:v][l]overlay=360:244:shortest=1[b];[b][r]overlay=964:244:shortest=1[v]' -map '[v]' -map 3:a -t 7 -c:a aac -b:a 128k "${video[@]}" "$dir/RunSight-Same-Speed.mp4"
ffmpeg -y -loglevel error -ss 1 -t 20 -i "$dir/RunSight-Full.mp4" -t 7 -i "$dir/RunSight-Same-Speed.mp4" -ss 107 -t 16 -i "$dir/RunSight-Full.mp4" -ss 153 -t 17 -i "$dir/RunSight-Full.mp4" -filter_complex '[0:v]setsar=1[v0];[1:v]setsar=1[v1];[2:v]setsar=1[v2];[3:v]setsar=1[v3];[v0][0:a][v1][1:a][v2][2:a][v3][3:a]concat=n=4:v=1:a=1[v][a]' -map '[v]' -map '[a]' -r 30 -c:a aac -b:a 128k "${video[@]}" "$dir/RunSight-Coaching.mp4"
for f in "$dir"/RunSight-*.mp4; do ffprobe -v error -show_entries format=filename,duration,size -show_entries stream=codec_name,width,height,nb_frames "$f"; done
