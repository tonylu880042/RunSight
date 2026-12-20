#!/bin/bash
set -eu
# Run from the recording directory. Preserve the earlier recording as the reference.
out="$1"
offset="$2"
video=(-c:v libx264 -crf 17 -pix_fmt yuv420p -preset veryfast -movflags +faststart)
full="$out/RunSight-V4-Full.mp4"
ffmpeg -y -loglevel error -ss "$offset" -i raw.mp4 -i cue111000.wav -i cue156000.wav -filter_complex '[0:v]fps=30,setsar=1[v];[1:a]adelay=111075:all=1[a];[2:a]adelay=156075:all=1[b];[a][b]amix=inputs=2:normalize=0,apad,aresample=48000[out]' -map '[v]' -map '[out]' -t 171 -c:a aac -b:a 128k "${video[@]}" "$full"
for name in walk jog; do
  if [ "$name" = walk ]; then at=9; else at=98; fi
  ffmpeg -y -loglevel error -loop 1 -framerate 30 -i "$name.png" -ss "$at" -t 4.1 -i "$out/RunSight-Full.mp4" -ss "$at" -t 4.1 -i "$full" -f lavfi -i anullsrc=r=48000:cl=mono -filter_complex '[1:v]setpts=2*(PTS-STARTPTS),fps=30,split[o1][o2];[2:v]setpts=2*(PTS-STARTPTS),fps=30,split[n1][n2];[o1]crop=210:374:756:154[a];[n1]crop=210:374:756:154[b];[o2]crop=210:112:756:418,scale=332:178[c];[n2]crop=210:112:756:418,scale=332:178[e];[0:v][a]overlay=56:270:shortest=1[f];[f][b]overlay=668:270:shortest=1[g];[g][c]overlay=274:382:shortest=1[h];[h][e]overlay=886:382:shortest=1[v]' -map '[v]' -map 3:a -t 8 -c:a aac -b:a 128k "${video[@]}" "$name.mp4"
done
ffmpeg -y -loglevel error -loop 1 -framerate 30 -i bg.png -ss 8.5 -t 7.1 -i "$full" -ss 98 -t 7.1 -i "$full" -f lavfi -i anullsrc=r=48000:cl=mono -filter_complex '[1:v]crop=210:374:756:154,scale=232:414[l];[2:v]crop=210:374:756:154,scale=232:414[r];[0:v][l]overlay=360:244:shortest=1[b];[b][r]overlay=964:244:shortest=1[v]' -map '[v]' -map 3:a -t 7 -c:a aac -b:a 128k "${video[@]}" speed.mp4
ffmpeg -y -loglevel error -i walk.mp4 -i jog.mp4 -i speed.mp4 -filter_complex '[0:v][0:a][1:v][1:a][2:v][2:a]concat=n=3:v=1:a=1[v][a]' -map '[v]' -map '[a]' -r 30 -c:a aac -b:a 128k "${video[@]}" "$out/RunSight-V4-Comparison.mp4"
ffmpeg -y -loglevel error -ss 1 -t 20 -i "$full" -i "$out/RunSight-V4-Comparison.mp4" -ss 107 -t 16 -i "$full" -ss 153 -t 17 -i "$full" -filter_complex '[0:v][0:a][1:v][1:a][2:v][2:a][3:v][3:a]concat=n=4:v=1:a=1[v][a]' -map '[v]' -map '[a]' -r 30 -c:a aac -b:a 128k "${video[@]}" "$out/RunSight-V4-Coaching.mp4"
