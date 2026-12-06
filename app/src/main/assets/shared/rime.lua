mydomain_candidate_order = require("mydomain_candidate_order")

-- 四个 lua 翻译器：组件名 = 全局变量名（lua_gears.cc:90 按名字取全局变量），
-- 改名要同时改 mydomain.custom.yaml 的 engine/translators/+ 与权重节点。
mydomain_calc = require("mydomain_calc")
mydomain_rmb = require("mydomain_rmb")
mydomain_unicode = require("mydomain_unicode")
mydomain_date = require("mydomain_date")
