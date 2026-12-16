#!/bin/bash
# dump tablet UI → list "text|desc|bounds"
A=$HOME/mnt/android/eudicai/adb.sh
$A '["-s","192.168.0.93:44895","shell","uiautomator dump /sdcard/Download/_ui.xml >/dev/null 2>&1; cat /sdcard/Download/_ui.xml"]' | python3 -c '
import sys,re
s=sys.stdin.read()
for m in re.finditer(r"<node [^>]*>",s):
  n=m.group(0); t=re.search(r" text=\"([^\"]*)\"",n).group(1); d=re.search(r"content-desc=\"([^\"]*)\"",n).group(1); b=re.search(r"bounds=\"([^\"]*)\"",n).group(1); ck=re.search(r"checked=\"([^\"]*)\"",n).group(1); rid=re.search(r"resource-id=\"([^\"]*)\"",n).group(1).split("/")[-1]
  if t or d or ck=="true": print(f"{t}|{d}|{rid}|{b}|{ck}")
'
