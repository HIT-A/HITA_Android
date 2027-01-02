package cn.limpu.hita.ui.eas.login

/**
 * aTrust 与教务都有只更新 DOM 或 hash 的页面。URL 只决定可以在哪个页面等待，
 * 页面稳定且没有交互中的验证后才能续跳。真正的教务身份仍由 /user/me 校验。
 */
internal class ShenzhenWebHandoff {
    enum class Action { WAIT, OPEN_ACADEMIC, CHECK_SESSION }

    private var lastReady = Action.WAIT
    private var lastUrl: String? = null

    /** 每个页面单独计数。同一 URL 的弹窗出现也必须重新等两次稳定采样。 */
    fun observe(url: String, result: String?): Action {
        val action = when {
            result != "true" -> Action.WAIT
            WebLoginSuccessPolicy.isShenzhenLanding(url) -> Action.CHECK_SESSION
            WebLoginSuccessPolicy.isShenzhenTrustPortalConnected(url) -> Action.OPEN_ACADEMIC
            else -> Action.WAIT
        }
        val stable = lastUrl == url && lastReady == action
        lastUrl = url
        lastReady = action
        return if (stable) action else Action.WAIT
    }

    companion object {
        // 只读控件可见性，不读取输入内容或点击任何验证控件。
        val interactionVisible = """
            function interactionVisible(allowPassword) {
              var controls = document.querySelectorAll(
                'input:not([type]):not([name]):not([id]),input[type=text]:not([id]):not([name]),' +
                'input[type=password],input[type=tel],input[autocomplete=one-time-code],' +
                'input[inputmode=numeric],input[placeholder*="验证码"],input[placeholder*="动态码"],' +
                'input[name*="otp" i],input[name*="code" i],input[id*="captcha" i],' +
                'input[id*="verify" i],input[id*="otp" i],input[id*="sms" i],' +
                '[role=dialog],[aria-modal=true],dialog[open],iframe[src*="captcha" i],' +
                'iframe[src*="verify" i],[class*="captcha" i],[class*="mfa-" i]'
              );
              return Array.prototype.some.call(controls, function(el) {
                if (allowPassword && (el.type === 'password' || el.autocomplete === 'username')) return false;
                var style = getComputedStyle(el);
                return el.getClientRects().length > 0 && style.visibility !== 'hidden' &&
                  style.display !== 'none' && el.type !== 'hidden';
              });
            }
        """.trimIndent()

        // 页面可能在原地址直接换成二次验证。仅填充仍在显示的深圳 CAS 表单，提交始终由用户完成。
        fun autofillScript(username: String, password: String) = """
            (function() {
              $interactionVisible
              if ((location.origin !== 'https://ids-hit-edu-cn-s.hitsz.edu.cn' &&
                   location.origin !== 'https://ids.hit.edu.cn') ||
                  !location.pathname.replace(/\/$/, '').endsWith('/authserver/login') ||
                  location.hash || interactionVisible(true)) return false;
              return ${EasWebCredentialPolicy.autofillScript(username, password)}
            })();
        """.trimIndent()

        // /portal/index 是未登录时也会加载的壳。没有明确的服务路由时还要有已登录控件。
        fun pageReadyScript(url: String): String {
            val requirePortalHome = WebLoginSuccessPolicy.isShenzhenTrustPortal(url) &&
                !WebLoginSuccessPolicy.isShenzhenTrustPortalConnected(url, allowIndex = false)
            return """
            (function() {
              $interactionVisible
              if (document.readyState !== 'complete' || !document.body || interactionVisible()) return false;
              if (!$requirePortalHome) return true;
              var actions = document.querySelectorAll('button,a,[role=button],[role=menuitem],[class*="logout" i]');
              return Array.prototype.some.call(actions, function(item) {
                return item.getClientRects().length > 0 && getComputedStyle(item).visibility !== 'hidden' &&
                  /^(退出登录|安全退出|注销|退出系统|log out|sign out)$/i.test((item.innerText || item.title || '').trim());
              });
            })();
            """.trimIndent()
        }
    }
}
