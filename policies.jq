# ============================================================
#  charging_control
#  Copyright (c) 2026 [Mr.Xie/@藍莓]
#  License: GPLv3 + 禁止商业售卖/禁止加密闭源
#  本项目完全免费，如果你花钱购买了此模块，说明你被骗了！
# ============================================================
# charging_control 策略过滤器
# 输入：/data/adb/charging_control.policies.json
# 参数：--argjson soc / --argjson temp / --argjson uon / --arg screen / --arg time / --arg fg
# 输出：命中策略的 actions，每行用 | 分隔（不用 TSV：IFS 里 tab 属空白，
#       连续空字段会被 shell 折叠，导致列错位）：
#   type  value_w  up  down  mask  step_ma  target_soc  by_time  enabled
#   on.power_w on.temp_up on.temp_down off.power_w off.temp_up off.temp_down max_power_w
# 说明：只做筛选，不执行任何动作；执行在 daemon.sh 的白名单 case 里。
# ⚠ 每行只输出一个 action：daemon.sh 的 while 用同一组变量名，多个 action 会互相污染。

def mins:
  split(":") | (.[0] | tonumber) * 60 + (.[1] | tonumber);

def trig:
  (.type) as $t |
  if $t == "time_range" then
    ($time | mins) as $n |
    (.from | mins) as $f |
    (.to | mins) as $e |
    (if $f <= $e then ($n >= $f and $n < $e) else ($n >= $f or $n < $e) end)
  elif $t == "screen" then
    (.state == $screen)
  elif $t == "app_foreground" then
    ((.package // "") as $p | ($p != "" and ($fg | contains($p))))
  elif $t == "soc_range" then
    (($soc >= .min) and ($soc <= .max))
  elif $t == "plugged" then
    ($uon == 1)
  elif $t == "battery_temp" then
    (($temp >= .min) and ($temp <= .max))
  else false end;

def cond:
  (.type) as $t |
  if $t == "plugged" then ($uon == 1)
  elif $t == "soc_range" then (($soc >= .min) and ($soc <= .max))
  elif $t == "temp_range" then (($temp >= .min) and ($temp <= .max))
  elif $t == "screen" then (.state == $screen)
  else false end;

.policies
| if type == "array" then . else [] end
| map(select(.enabled != false))
| sort_by(-(.priority // 0))
| map(select(
    (((.triggers // []) | map(trig) | any) == true)
    and
    (((.conditions // []) | map(cond) | all) == true)
  ))
| .[0] // empty
| .actions // []
| .[]
| [
    (.type // ""),
    (.value_w // "" | tostring),
    (.up // "" | tostring),
    (.down // "" | tostring),
    (.mask // "" | tostring),
    (.step_ma // "" | tostring),
    (.target_soc // "" | tostring),
    (.by_time // ""),
    (.enabled // "" | tostring),
    (.on.power_w // "" | tostring),
    (.on.temp_up // "" | tostring),
    (.on.temp_down // "" | tostring),
    (.off.power_w // "" | tostring),
    (.off.temp_up // "" | tostring),
    (.off.temp_down // "" | tostring),
    (.max_power_w // "" | tostring)
  ]
| join("|")
