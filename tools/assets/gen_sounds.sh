#!/bin/bash
# The companion's own voice: short synthesised chirps, original to this project. Needs ffmpeg. usage: gen_sounds.sh
set -eu
OUT=$(dirname "$0")/../../mc-common/src/main/resources/assets/playertwo/sounds/companion; mkdir -p "$OUT"
make() { # name, seconds, expression of t
  ffmpeg -hide_banner -loglevel error -y -f lavfi -i "aevalsrc='$3':s=22050:d=$2" -af "afade=t=in:d=0.01,afade=t=out:st=$(awk "BEGIN{print $2*0.6}"):d=$(awk "BEGIN{print $2*0.4}")" \
    -ac 1 -c:a libvorbis -q:a 3 -fflags +bitexact -flags:a +bitexact "$OUT/$1.ogg"
}
# a falling yelp, in two pitches
make hurt1 0.18 '0.5*sin(2*PI*(620*t-900*t*t))+0.2*sin(2*PI*(1240*t-1800*t*t))'
make hurt2 0.16 '0.5*sin(2*PI*(540*t-800*t*t))+0.2*sin(2*PI*(1080*t-1600*t*t))'
# three steps down
make death 0.75 '0.45*sin(2*PI*t*if(lt(t,0.22),520,if(lt(t,0.44),390,260)))+0.15*sin(4*PI*t*if(lt(t,0.22),520,if(lt(t,0.44),390,260)))'
# a quiet two-note hum
make hum1 0.45 '0.22*sin(2*PI*t*if(lt(t,0.2),392,494))'
make hum2 0.45 '0.22*sin(2*PI*t*if(lt(t,0.2),494,440))'
