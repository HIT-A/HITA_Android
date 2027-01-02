package cn.limpu.hita.data.source.web.campus

import cn.limpu.hita.data.model.campus.BenbuCardBalanceResult
import cn.limpu.hita.data.model.campus.PortalCardSpending
import cn.limpu.hita.data.model.campus.PortalCardTransaction
import cn.limpu.hita.data.model.campus.WeihaiCardPollResult
import com.google.gson.Gson
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 本部/威海校园卡金额解析与 WebView JS 桥返回值解码（纯函数，不做 Mock）。 */
internal object CampusPortalCardValueParser {
    private val BENBU_YUAN_REGEX = Regex("""^[¥￥]?\s*(-?(?:\d{1,9}|\d{1,3}(?:,\d{3}){1,2})(?:\.\d{1,2})?)\s*元?$""")
    private val WEIHAI_PLAIN_YUAN_REGEX = Regex("""^(-?\d{1,9}(?:\.\d{1,2})?)$""")
    private val gson = Gson()

    fun parseFormattedYuanToCents(raw: String): Int? {
        val match = BENBU_YUAN_REGEX.find(raw.trim()) ?: return null
        return decimalStringToCents(match.groupValues[1].replace(",", ""))
    }

    fun parsePlainYuanToCents(raw: String): Int? {
        val match = WEIHAI_PLAIN_YUAN_REGEX.find(raw.trim()) ?: return null
        return decimalStringToCents(match.groupValues[1])
    }

    private fun decimalStringToCents(numeric: String): Int? {
        if (numeric.isEmpty()) return null
        val negative = numeric.startsWith("-")
        val unsigned = if (negative) numeric.drop(1) else numeric
        val parts = unsigned.split(".")
        if (parts.size !in 1..2) return null
        val whole = parts[0].toLongOrNull() ?: return null
        val fraction = if (parts.size == 2) {
            when (parts[1].length) {
                1 -> (parts[1].toIntOrNull() ?: return null) * 10L
                2 -> (parts[1].toIntOrNull() ?: return null).toLong()
                else -> return null
            }
        } else 0L
        val total = whole * 100L + fraction
        val signed = if (negative) -total else total
        return if (signed in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) signed.toInt() else null
    }

    /**
     * Android `evaluateJavascript` 回调是 JSON 编码值（如 `"\"money:1.5\""`）。
     * 解一层 JSON 字符串外壳；若本身就是 JSON 数组/数字文本则原样返回。
     */
    fun decodeJsBridgeValue(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "\"\"") return ""
        val decoded = runCatching { JSONTokener(trimmed).nextValue() }.getOrNull()
        return when (decoded) {
            is String -> decoded.trim()
            null, JSONObject.NULL -> ""
            else -> decoded.toString()
        }
    }

    fun jsonStringLiteral(value: String): String = gson.toJson(value)

    fun parseExactNonNegativeInt(element: Any?): Int? {
        if (element is Boolean || element == null || element == JSONObject.NULL) return null
        val number = when (element) {
            is Int -> element.toLong()
            is Long -> element
            is Number -> {
                val d = element.toDouble()
                if (!d.isFinite() || d != Math.rint(d)) return null
                d.toLong()
            }
            else -> return null
        }
        return if (number in 0..Int.MAX_VALUE) number.toInt() else null
    }
}

internal object BenbuCampusCardProtocol {
    const val PORTAL_HOME_URL = "https://i.hit.edu.cn/portal/home/"
    const val CARD_DETAIL_URL = "https://i.hit.edu.cn/portal/card/detail"
    val EXCLUDED_PROXY_HOSTS = listOf("i.hit.edu.cn", "ids.hit.edu.cn")

    private val ALLOWED_NAV_HOSTS = setOf("i.hit.edu.cn", "ids.hit.edu.cn", "ivpn.hit.edu.cn", "vpn.hit.edu.cn")

    fun isBenbuPortalOrigin(url: String?): Boolean {
        val uri = parseUri(url) ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("i.hit.edu.cn", ignoreCase = true) &&
            (uri.port == -1 || uri.port == 443)
    }

    fun isPortalHomeUrl(url: String?): Boolean {
        if (!isBenbuPortalOrigin(url)) return false
        val path = parseUri(url)?.rawPath.orEmpty()
        return path in setOf("/portal", "/portal/", "/portal/home", "/portal/home/")
    }

    fun isCardDetailUrl(url: String?): Boolean {
        if (!isBenbuPortalOrigin(url)) return false
        val path = parseUri(url)?.rawPath.orEmpty()
        return path in setOf("/portal/card/detail", "/portal/card/detail/")
    }

    fun isCasAuthUrl(url: String?): Boolean {
        val uri = parseUri(url) ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            (uri.port == -1 || uri.port == 443) &&
            uri.host.lowercase() in setOf("ids.hit.edu.cn", "ivpn.hit.edu.cn", "vpn.hit.edu.cn")
    }

    fun isAllowedWebNavigation(url: String?): Boolean {
        val uri = parseUri(url) ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.port != -1 && uri.port != 443) return false
        return uri.host.lowercase() in ALLOWED_NAV_HOSTS
    }

    fun parseBalance(raw: String?, expectedStudentId: String?): BenbuCardBalanceResult {
        val normalized = CampusPortalCardValueParser.decodeJsBridgeValue(raw)
        if (normalized.isEmpty()) return BenbuCardBalanceResult.NotReady

        // 兼容回调外层或内层双重编码的数组字符串。
        val array = parseJsonArrayLenient(normalized, depth = 0) ?: return BenbuCardBalanceResult.NotReady
        if (array.length() != 2) return BenbuCardBalanceResult.NotReady
        val owner = (array.opt(0) as? String)?.trim().orEmpty()
        val amountText = (array.opt(1) as? String)?.trim().orEmpty()
        if (owner.isEmpty()) return BenbuCardBalanceResult.NotReady

        // expectedStudentId 为 null 表示显式按门户当前账号读取；非 null 但空白表示学号身份尚未就绪，不能展示或按空串哈希落缓存。
        if (expectedStudentId != null && expectedStudentId.trim().isEmpty()) return BenbuCardBalanceResult.NotReady
        val expected = expectedStudentId?.trim().orEmpty()
        if (expected.isNotEmpty() && owner != expected) return BenbuCardBalanceResult.AccountMismatch

        val cents = CampusPortalCardValueParser.parseFormattedYuanToCents(amountText)
            ?: return BenbuCardBalanceResult.NotReady
        val status = if (expected.isEmpty()) "当前门户账号" else "正常"
        return BenbuCardBalanceResult.Ready(cents, status)
    }

    fun parseSpending(raw: String?): PortalCardSpending? {
        val normalized = CampusPortalCardValueParser.decodeJsBridgeValue(raw)
        if (normalized.isEmpty()) return null
        val array = parseJsonArrayLenient(normalized, depth = 0) ?: return null
        if (array.length() != 13 && array.length() != 14) return null

        val fields = IntArray(13)
        for (i in 0 until 13) {
            fields[i] = CampusPortalCardValueParser.parseExactNonNegativeInt(array.opt(i)) ?: return null
        }
        val count = fields[0]
        val total = fields[1]
        val today = fields[2]
        val skipped = fields[3]
        val week = fields[4]
        val month = fields[5]
        val daily = fields.slice(6 until 13)
        if (today > total || count + skipped > 500 || (count == 0) != (total == 0)) return null
        if (daily[6] != today || daily.sum() != total || week > total) return null

        val transactions = ArrayList<PortalCardTransaction>()
        if (array.length() == 14) {
            val rawRows = array.optJSONArray(13) ?: return null
            if (rawRows.length() > 500) return null
            for (idx in 0 until rawRows.length()) {
                val row = rawRows.optJSONObject(idx) ?: return null
                // tranamt 必须严格为负整数（且不能是布尔值）。
                val signedAmt = parseSignedInt(row.opt("tranamt")) ?: return null
                if (signedAmt >= 0) return null
                val effectDate = row.optString("effectdate", null) ?: return null
                val tranName = row.optString("tranname", null) ?: return null
                val mercName = row.optString("mercname", null) ?: return null
                val timeInfo = formatEffectDate(effectDate)
                val method = tranName.trim()
                val merchant = mercName.trim()
                val displayMerchant = merchant.ifEmpty { method.ifEmpty { "校园卡消费" } }
                transactions.add(
                    PortalCardTransaction(
                        id = "benbu-$effectDate-$signedAmt-$idx",
                        amountCents = signedAmt,
                        occurredAtText = timeInfo,
                        merchant = displayMerchant,
                        method = method,
                    ),
                )
            }
        }

        return PortalCardSpending(
            count = count,
            skipped = skipped,
            totalCents = total,
            todayCents = today,
            weekCents = week,
            monthCents = month,
            dailyCents = daily,
            transactions = transactions,
        )
    }

    fun spendingErrorMessage(raw: String): String {
        val code = raw.trim('"', ' ', '\n', '\r', '\t')
        if (code.startsWith("http-") && code.length == 8 && code.drop(5).all(Char::isDigit)) {
            return "流水请求失败（HTTP ${code.drop(5)}）"
        }
        return when (code) {
            "route" -> "门户页面已切换，请刷新校园卡"
            "response" -> "门户未返回流水数据，请刷新校园卡"
            "portal" -> "门户返回流水查询错误"
            "records" -> "未获取到流水总笔数"
            "rows" -> "流水列表格式异常"
            "limit" -> "近一个月流水超过 500 笔"
            "changed" -> "查询期间流水有变动，请重试"
            "incomplete" -> "流水分页不完整，请重试"
            "amount" -> "无法识别流水金额"
            "type" -> "无法识别流水交易类型"
            "date" -> "无法识别流水日期"
            "timeout" -> "流水请求超时"
            "network" -> "流水请求未完成，请检查网络或刷新校园卡"
            else -> "未取得有效统计结果"
        }
    }

    val BALANCE_SCRIPT: String = """
        (function () {
          if (location.origin !== 'https://i.hit.edu.cn' ||
              !['/portal/card/detail', '/portal/card/detail/'].includes(location.pathname)) return '';
          for (const label of document.querySelectorAll('[class*="statistic-title"]')) {
            if (label.innerText.trim() !== '卡内余额' || !label.getClientRects().length) continue;
            const amount = label.nextElementSibling;
            const card = label.closest('[class*="card-body"]');
            if (!amount || !card || !amount.getClientRects().length || card.querySelector('[class*="skeleton"]')) continue;
            for (const key of card.querySelectorAll('span')) {
              if (key.innerText.trim() !== '编号' || !key.getClientRects().length) continue;
              const value = key.parentElement && key.parentElement.nextElementSibling;
              if (!value || !value.getClientRects().length) continue;
              const id = value.innerText.trim();
              if (id && amount.innerText.trim()) return JSON.stringify([id, amount.innerText.trim()]);
            }
          }
          return '';
        })()
    """.trimIndent()

    fun spendingScript(revision: Int, includeDetails: Boolean = true): String {
        val ledgerLiteral = if (includeDetails) "[]" else "null"
        return SPENDING_SCRIPT_TEMPLATE
            .replace("__REVISION__", revision.toString())
            .replace("__LEDGER_LITERAL__", ledgerLiteral)
    }

    private val SPENDING_SCRIPT_TEMPLATE: String = """
        (function () {
          if (location.origin !== 'https://i.hit.edu.cn' ||
              !['/portal/card/detail','/portal/card/detail/'].includes(location.pathname)) return 'route';
          const key = Symbol.for('hita.benbu.spending');
          const previous = window[key];
          if (previous && previous.id === __REVISION__) {
            if (previous.result) delete window[key];
            return previous.result;
          }
          if (previous) previous.controller.abort();
          const controller = new AbortController();
          const job = {id: __REVISION__, controller, result: ''};
          window[key] = job;
          const timer = setTimeout(() => controller.abort(), 27000);
          (async () => {
            const now = Date.now() + 28800000;
            const days = Array.from({length:7}, (_,i) =>
              new Date(now - (6-i)*86400000).toISOString().slice(0,10).replace(/-/g,''));
            const daily = Array(7).fill(0);
            const ledger = __LEDGER_LITERAL__;
            const monday = days[6 - (new Date(now).getUTCDay()+6)%7];
            let month = 0, week = 0;
            let skipped = 0, reason = "", count = 0, total = 0, today = 0, seen = 0, expected = -1;
            const pause = () => new Promise(resolve => setTimeout(resolve, 160));
            const queryCount = () => performance.getEntriesByType('resource').filter(item =>
              item.name.split('?')[0].endsWith('/portal_api/ykt/query_trans')).length;
            const findRange = text => Array.from(document.querySelectorAll('label')).find(el =>
              el.textContent.trim() === text && el.querySelector('input[type=radio]'));
            const alive = () => !controller.signal.aborted && window[key] === job;
            const change = async element => {
              if (!element || !alive()) return false;
              const completed = queryCount();
              element.click();
              while (alive() && queryCount() <= completed) await pause();
              await pause();
              return alive();
            };
            while (alive() && !findRange('近一个月')) await pause();
            if (!alive()) return 'timeout';
            const monthOption = findRange('近一个月');
            if (monthOption.querySelector('input').checked) {
              if (!await change(findRange('近一周'))) return 'timeout';
            }
            if (!await change(monthOption)) return 'timeout';
            for (let current = 1; current <= 25; current++) {
              if (!alive()) return 'timeout';
              const table = Array.from(document.querySelectorAll('table')).find(el =>
                el.querySelector('thead')?.textContent.includes('消费金额'));
              if (!table) return 'rows';
              const headers = Array.from(table.querySelectorAll('thead th')).map(el => el.textContent.trim());
              const indexes = ['交易名称','交易时间','消费金额'].map(name => headers.indexOf(name));
              if (indexes.includes(-1)) return 'rows';
              const shop = headers.findIndex(h => /^(商户名称|商户名|消费地点|交易地点|商户|交易商户)$/.test(h));
              const cells = Array.from(table.querySelectorAll('tbody tr')).filter(tr =>
                tr.cells.length >= headers.length && !tr.className.includes('measure'));
              const rows = cells.map(tr => ({
                merchant: shop < 0 ? '' : tr.cells[shop].textContent.trim().slice(0,80),
                tranname: tr.cells[indexes[0]].textContent,
                occtime: tr.cells[indexes[1]].textContent,
                tranamt: tr.cells[indexes[2]].textContent
              }));
              const pagination = document.querySelector('[class*="pagination-total-text"]');
              const match = pagination?.textContent.match(/[0-9]+/);
              if (!match && !rows.length && !table.querySelector('[class*="empty"]')) return 'rows';
              if (!match && rows.length >= 20) return 'records';
              const records = match ? Number(match[0]) : rows.length;
              if (current === 1) expected = records;
              if (records > 500) return 'limit';
              if (records !== expected) return 'changed';
              if (!Array.isArray(rows) || seen + rows.length > expected) return 'rows';
              for (const row of rows) {
                const name = String(row?.tranname || '').trim();
                if (/充值|补贴|退款|退费|撤销|冲正|冲销|转账|圈存|存款|返还/.test(name)) continue;
                const value = String(row?.tranamt ?? '').replace(/[￥¥元 ]/g,'').replace(/^−/,'-');
                if (!/^[+-]?(?:[0-9]{1,8}|[0-9]{1,3}(?:,[0-9]{3}){1,2})([.][0-9]{1,2})?$/.test(value)) {
                  skipped++; reason = 'amount'; continue;
                }
                const amount = Number(value.replace(/,/g,''));
                if (!/消费|扣款|支付|餐费|扣费|购餐|购物/.test(name) && amount > 0) {
                  skipped++; reason = 'type'; continue;
                }
                if (amount === 0) continue;
                const time = String(row.occtime || '').trim();
                const parts = /^(20[0-9]{2})[-/.年]([0-9]{1,2})[-/.月]([0-9]{1,2})/.exec(time);
                let day = parts ? parts[1]+parts[2].padStart(2,'0')+parts[3].padStart(2,'0') : time.slice(0,8);
                if (/^[0-9]{10}$|^[0-9]{13}$/.test(time)) {
                  day = new Date(Number(time)*(time.length===10?1000:1)+28800000).toISOString().slice(0,10).replace(/-/g,'');
                }
                if (!/^20[0-9]{2}(0[1-9]|1[012])(0[1-9]|[12][0-9]|3[01])$/.test(day)) {
                  skipped++; reason = 'date'; continue;
                }
                const cents = Math.round(Math.abs(amount) * 100);
                if (!cents) continue;
                if (day > days[6]) continue;
                if (ledger) {
                  const clock = time.match(/(?:[ T]|^\d{8})([0-9]{2}):?([0-9]{2})(?::?([0-9]{2}))?/);
                  const stamp = /^[0-9]{10}$|^[0-9]{13}$/.test(time) ? time :
                    day + (clock ? clock[1]+clock[2]+(clock[3]||'00') : '');
                  ledger.push({effectdate:stamp,tranamt:-cents,tranname:name.slice(0,64),mercname:row.merchant});
                }
                if (day.slice(0,6) === days[6].slice(0,6)) month += cents;
                if (day >= monday) week += cents;
                const index = days.indexOf(day);
                if (index < 0) continue;
                daily[index] += cents;
                count++;
                total += cents;
                if (index === 6) today += cents;
              }
              seen += rows.length;
              if (seen === expected) {
                if (!count && !month && skipped) return reason;
                const summary = [count,total,today,skipped,week,month,...daily];
                if (ledger) summary.push(ledger);
                return JSON.stringify(summary);
              }
              if (!rows.length) return 'incomplete';
              const next = document.querySelector('li[class*="pagination-next"] button');
              if (!next || next.disabled || !await change(next)) return 'incomplete';
            }
            return 'incomplete';
          })().then(result => { job.result = result; }).catch(() => { job.result = controller.signal.aborted ? 'timeout' : 'network'; })
            .finally(() => clearTimeout(timer));
          return '';
        })()
    """.trimIndent()

    private fun parseJsonArrayLenient(raw: String, depth: Int): JSONArray? {
        if (depth > 2) return null
        val trimmed = raw.trim()
        return try {
            JSONArray(trimmed)
        } catch (_: Exception) {
            val inner = runCatching { JSONTokener(trimmed).nextValue() as? String }.getOrNull()
            if (inner != null) parseJsonArrayLenient(inner, depth + 1) else null
        }
    }

    private fun parseSignedInt(value: Any?): Int? {
        if (value is Boolean || value == null || value == JSONObject.NULL) return null
        return when (value) {
            is Int -> value
            is Long -> value.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
            is Number -> {
                val d = value.toDouble()
                if (d.isFinite() && d == Math.rint(d) && d in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) d.toInt() else null
            }
            else -> null
        }
    }

    private fun formatEffectDate(raw: String): String {
        val trimmed = raw.trim()
        if ((trimmed.length == 10 || trimmed.length == 13) && trimmed.all(Char::isDigit)) {
            val epochSeconds = trimmed.toLong() / (if (trimmed.length == 13) 1000L else 1L)
            return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply {
                timeZone = TimeZone.getTimeZone("Asia/Shanghai")
            }.format(Date(epochSeconds * 1000L))
        }
        if (trimmed.all(Char::isDigit) && (trimmed.length == 14 || trimmed.length == 8)) {
            val pattern = if (trimmed.length == 14) "yyyyMMddHHmmss" else "yyyyMMdd"
            val display = if (trimmed.length == 14) "yyyy-MM-dd HH:mm:ss" else "yyyy-MM-dd"
            val parser = SimpleDateFormat(pattern, Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }
            val formatted = runCatching { parser.parse(trimmed)?.let { SimpleDateFormat(display, Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }.format(it) } }.getOrNull()
            if (formatted != null) return formatted
        }
        return trimmed
    }
}

internal object WeihaiCampusCardProtocol {
    const val LOGIN_URL =
        "https://sso.mp.sinojy.cn/commonThirdAuthorize/CAS?domain=hebgydxwh.mp.sinojy.cn&other_param=%26redirect_uri_domain%3Dhebgydxwh.mp.sinojy.cn"

    private val ALLOWED_NAV_HOSTS = setOf("hebgydxwh.mp.sinojy.cn", "sso.mp.sinojy.cn", "ids.hit.edu.cn")

    fun isCardPageUrl(url: String?): Boolean {
        val uri = parseUri(url) ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("hebgydxwh.mp.sinojy.cn", ignoreCase = true) &&
            (uri.port == -1 || uri.port == 443)
    }

    fun isAllowedWebNavigation(url: String?): Boolean {
        val uri = parseUri(url) ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.port != -1 && uri.port != 443) return false
        return uri.host.lowercase() in ALLOWED_NAV_HOSTS
    }

    fun balanceScript(revision: Int, expectedStudentId: String?): String =
        WEIHAI_BALANCE_TEMPLATE
            .replace("__REVISION__", revision.toString())
            .replace("__STUDENT_LITERAL__", CampusPortalCardValueParser.jsonStringLiteral(expectedStudentId?.trim().orEmpty()))

    fun parseBalanceResult(raw: String?): WeihaiCardPollResult {
        var result = raw?.trim().orEmpty()
        if (result.startsWith("\"")) {
            val unquoted = runCatching { JSONTokener(result).nextValue() as? String }.getOrNull() ?: return WeihaiCardPollResult.Failed
            result = unquoted.trim()
        }
        return when (result) {
            "pending", "" -> WeihaiCardPollResult.Pending
            "guest" -> WeihaiCardPollResult.Guest
            "auth" -> WeihaiCardPollResult.AuthExpired
            "mismatch" -> WeihaiCardPollResult.AccountMismatch
            else -> if (result.startsWith("money:")) {
                val cents = CampusPortalCardValueParser.parsePlainYuanToCents(result.drop(6))
                if (cents != null) WeihaiCardPollResult.Balance(cents) else WeihaiCardPollResult.Failed
            } else {
                WeihaiCardPollResult.Failed
            }
        }
    }

    private val WEIHAI_BALANCE_TEMPLATE: String = """
        (function () {
          if (location.origin !== 'https://hebgydxwh.mp.sinojy.cn') return 'pending';
          const windows = [window];
          for (const frame of document.querySelectorAll('iframe')) {
            try {
              if (frame.contentWindow.location.origin === location.origin) windows.push(frame.contentWindow);
            } catch (_) {}
          }
          let user;
          for (const w of windows) {
            try {
              const data = JSON.parse(w.sessionStorage.getItem('userBaseInfo'));
              if (data && data.userInfoId) { user = data; break; }
            } catch (_) {}
          }
          const id = Number(user && user.userInfoId);
          const no = String(user && (user.payUserNO || user.userNumber) || '').trim();
          if (!no || !Number.isSafeInteger(id) || id <= 0) {
            const text = document.body && document.body.innerText || '';
            return text.includes('忘记密码') && text.includes('还没有账号') ? 'guest' : 'pending';
          }
          const expected = __STUDENT_LITERAL__;
          if (expected && no !== expected) return 'mismatch';
          const key = __REVISION__ + ':' + id + ':' + no;
          const last = window.__hitaWeihaiBalance;
          if (last && last.key === key) return last.result;

          let post;
          for (const w of windows) {
            try {
              const chunks = w['webpackJsonpnew-react'];
              if (!chunks || !chunks.push || (Array.isArray(chunks) && chunks.push === w.Array.prototype.push)) continue;
              let loader;
              const moduleId = 'hitaCard_' + Date.now();
              chunks.push([[moduleId], { [moduleId]: (m, e, r) => { loader = r; } }, [[moduleId]]]);
              if (!loader || !loader.m) continue;
              for (const name of Object.keys(loader.m)) {
                if (!String(loader.m[name]).includes('requestSiteDomain')) continue;
                const client = loader(name);
                if (client && typeof client.b === 'function') { post = client.b; break; }
              }
              if (post) break;
            } catch (_) {}
          }
          if (!post) return 'pending';
          const state = {key, result: 'pending'};
          window.__hitaWeihaiBalance = state;
          Promise.resolve().then(() => post(location.origin + '/api/rechargeMobileService/selectAndCheckOrder', {
            merchantId: 111399, rechMerMapId: 184, userInfoId: id, custRechNo: no
          })).then(response => {
            const data = response && response.data !== undefined ? response.data : response;
            if (data && String(data.code) === '40310001') { state.result = 'auth'; return; }
            if (!data || String(data.code) !== '30300000') { state.result = 'failed'; return; }
            const device = data.datajson.deviceInfo[0];
            const field = device.infos.find(item => item && item.key === 'money');
            const amount = field && field.keyValue != null ? String(field.keyValue).trim().replace(/元$/, '').trim() : '';
            state.result = amount ? 'money:' + amount : 'failed';
          }).catch(() => { state.result = 'failed'; });
          return state.result;
        })()
    """.trimIndent()
}

private fun parseUri(url: String?): java.net.URI? {
    if (url.isNullOrBlank()) return null
    return runCatching { java.net.URI(url) }.getOrNull()
}
