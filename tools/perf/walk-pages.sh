# 在手机上跑：由 walk-pages.ps1 推过来，不单独用。
# 用法：sh walk-pages.sh <页面清单> <输出目录> <停稳等几秒> <测几秒> [shot]
# 清单一行一页：名字|分类色块的 x|y|页面入口的 x|y。每一页从首页点进去，测打开和停稳后两段，再回首页。
# 输出：每页一组文件，前缀是两位序号。.t 时间和进程 CPU；.open 打开那一段的逐帧数据；.th0/.th1 停稳前后各线程的 CPU；
# .sf 停稳时屏幕收到的帧；.sens 停稳时开着的传感器；.left 退回分类页 3 秒后还占着的东西；.png 截图。
P=dev.toolbox; L=$1; O=$2; SETTLE=$3; WINDOW=$4; SHOT=$5
rm -rf "$O"; mkdir -p "$O"
# 记一笔：名字、开机后的秒数、进程号、进程用掉的 CPU（用户态和内核态，单位 10 ms）
tick() { echo "$1 $(cut -d' ' -f1 /proc/uptime) $p $(sed 's/.*) //' /proc/$p/stat | cut -d' ' -f12,13)"; }
i=0
while IFS='|' read name cx cy tx ty; do
  i=$((i+1)); f=$O/$(printf %02d $i); echo "name $name" >$f.t; p=$(pidof $P)
  input tap $cx $cy; sleep 1.3
  dumpsys gfxinfo $P reset >/dev/null; tick open0 >>$f.t
  input tap $tx $ty; sleep 0.9
  dumpsys gfxinfo $P framestats >$f.open 2>/dev/null
  sleep $SETTLE
  dumpsys SurfaceFlinger --timestats -clear -enable >/dev/null 2>&1
  cat /proc/$p/task/*/stat >$f.th0 2>/dev/null; tick win0 >>$f.t
  sleep $WINDOW
  tick win1 >>$f.t; cat /proc/$p/task/*/stat >$f.th1 2>/dev/null
  dumpsys SurfaceFlinger --timestats -dump -disable 2>/dev/null | grep -E '^(layerName|totalFrames) ' >$f.sf
  dumpsys sensorservice | grep -A60 'Active sensors' | grep 'handle=0x' | head -20 >$f.sens
  echo "end $(pidof $P)" >>$f.t
  [ "$SHOT" = shot ] && screencap -p $f.png 2>/dev/null
  # 退回分类页，等 3 秒，看手上还剩什么：分类页什么都不读，传感器、麦克风、相机、常亮应该都放掉了
  input keyevent KEYCODE_BACK; sleep 3
  u=$(stat -c %u /proc/$p 2>/dev/null)
  { dumpsys sensorservice | grep "| uid $u " | sed 's/.*/sensor/'
    cat /proc/$p/task/*/comm | grep -E '^(microphone|audio-output|camera-analysis|usb-serial-read|metronome-vibra)$'
    dumpsys power | grep -E '^ +[A-Z_]+_WAKE_LOCK ' | grep -E "uid=$u[ )]|WorkSource.$u[ }]" | sed 's/^ *\([A-Z_]*\).*/\1/'; } >$f.left 2>/dev/null
  # 一路返回到桌面，再把 app 叫到前面：不管刚才停在哪一层，下一页都从首页开始
  for k in 1 2; do input keyevent KEYCODE_BACK; sleep 0.7; done
  am start -n $P/.MainActivity >/dev/null 2>&1; sleep 1.2
done <"$L"
echo finished >"$O/done"
