package cn.limpu.hita.ui.eas.login

internal object BenbuSliderPopupLayout {
    // Keep the school dialog in the part of the WebView that is actually visible.
    val script = """
        (function() {
          if (window.__hitaFitSliderPopup || !document.documentElement ||
              !window.CSS || !CSS.supports('translate', '0 1px')) return;

          var active = null;
          var originalTranslate = '';
          var originalPriority = '';
          var originalAxes = [];
          var offset = 0;
          var framePending = false;

          function restore() {
            if (active) active.style.setProperty('translate', originalTranslate, originalPriority);
            active = null;
            offset = 0;
          }

          function isPanel(rect) {
            var layout = document.documentElement;
            var isScreenSized = rect.width >= layout.clientWidth * 0.95 &&
              rect.height >= layout.clientHeight * 0.85;
            return rect.width > 0 && rect.height > 0 && !isScreenSized;
          }

          function popup() {
            var slider = document.getElementById('sliderCaptchaDiv');
            if (!slider || getComputedStyle(slider).visibility === 'hidden') return null;

            // The slider can be inside a separate dialog card or wrapped by its own backdrop.
            var visual = slider.querySelector('canvas, img');
            var node = visual ? visual.parentElement : slider;
            var fallback = isPanel(slider.getBoundingClientRect()) ? slider : null;
            var panel = null;
            for (; node && node !== document.body; node = node.parentElement) {
              var rect = node.getBoundingClientRect();
              if (!isPanel(rect)) {
                if (rect.width && rect.height) break;
                continue;
              }
              var position = getComputedStyle(node).position;
              if (position === 'absolute' || position === 'fixed' ||
                  node.getAttribute('role') === 'dialog' || node.tagName === 'DIALOG') {
                panel = node;
              }
            }
            return panel || fallback;
          }

          function fit() {
            framePending = false;
            var panel = popup();
            if (panel !== active) {
              restore();
              if (panel) {
                active = panel;
                originalTranslate = panel.style.getPropertyValue('translate');
                originalPriority = panel.style.getPropertyPriority('translate');
                var translate = getComputedStyle(panel).translate;
                originalAxes = translate && translate !== 'none'
                  ? translate.match(/calc\([^)]*\)|\S+/g) || [] : [];
              }
            }
            if (!active) return;

            var viewport = window.visualViewport;
            var visibleTop = viewport ? viewport.offsetTop : 0;
            var visibleHeight = viewport ? viewport.height : window.innerHeight;
            if (!visibleHeight) return;
            var margin = 8;
            var bounds = active.getBoundingClientRect();
            var originalTop = bounds.top - offset;
            var minTop = visibleTop + margin;
            var maxTop = Math.max(minTop, visibleTop + visibleHeight - margin - bounds.height);
            var correction = Math.round(Math.min(maxTop, Math.max(minTop, originalTop)) - originalTop);
            if (correction === offset) return;
            if (correction === 0) {
              active.style.setProperty('translate', originalTranslate, originalPriority);
            } else {
              var x = originalAxes[0] || '0px';
              var y = originalAxes[1] || '0px';
              var z = originalAxes[2] ? ' ' + originalAxes[2] : '';
              var translated = x + ' calc(' + y + ' + ' + correction + 'px)' + z;
              if (!CSS.supports('translate', translated)) return;
              active.style.setProperty('translate', translated, 'important');
            }
            offset = correction;
          }

          function scheduleFit() {
            if (framePending) return;
            framePending = true;
            window.requestAnimationFrame(fit);
          }

          window.__hitaFitSliderPopup = true;
          new MutationObserver(scheduleFit).observe(document.documentElement, {
            attributes: true,
            attributeFilter: ['class', 'style', 'hidden'],
            childList: true,
            subtree: true
          });
          if (window.visualViewport) {
            window.visualViewport.addEventListener('resize', scheduleFit);
            window.visualViewport.addEventListener('scroll', scheduleFit);
          }
          document.addEventListener('load', scheduleFit, true);
          window.addEventListener('resize', scheduleFit);
          scheduleFit();
        })();
    """.trimIndent()
}
