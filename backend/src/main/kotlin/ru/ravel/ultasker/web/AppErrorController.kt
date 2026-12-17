package ru.ravel.ultasker.web

import io.swagger.v3.oas.annotations.Hidden
import jakarta.servlet.RequestDispatcher
import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.webmvc.error.ErrorController
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.util.HtmlUtils

/**
 * Renders styled ULTasker 4xx / 5xx HTML error pages for browser requests while preserving
 * structured JSON error payloads for REST API, MCP, and OpenAPI clients.
 */
@Hidden
@Controller
class AppErrorController : ErrorController {

    @RequestMapping("/error")
    fun handleError(request: HttpServletRequest): ResponseEntity<Any> {
        val rawStatus = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE)
        val statusCode = (rawStatus as? Int)
            ?: rawStatus?.toString()?.toIntOrNull()
            ?: HttpStatus.INTERNAL_SERVER_ERROR.value()
        val httpStatus = HttpStatus.resolve(statusCode) ?: HttpStatus.INTERNAL_SERVER_ERROR
        val path = (request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) as? String)
            ?: request.requestURI
            ?: "/"

        val accept = request.getHeader(HttpHeaders.ACCEPT).orEmpty()
        val isApiPath = path.startsWith("/api/") || path.startsWith("/mcp") || path.startsWith("/v3/api-docs")
        val wantsHtml = !isApiPath && (accept.contains(MediaType.TEXT_HTML_VALUE) || !accept.contains(MediaType.APPLICATION_JSON_VALUE))

        if (!wantsHtml) {
            return ResponseEntity.status(httpStatus)
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    mapOf(
                        "ok" to false,
                        "status" to statusCode,
                        "error" to defaultTitleRu(statusCode),
                        "path" to path
                    )
                )
        }

        val html = renderErrorHtml(statusCode, path)
        return ResponseEntity.status(httpStatus)
            .contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
            .body(html)
    }

    private fun defaultTitleRu(code: Int): String = when (code) {
        400 -> "Некорректный запрос"
        401 -> "Требуется авторизация"
        403 -> "Доступ запрещён"
        404 -> "Страница не найдена"
        405 -> "Метод не поддерживается"
        408 -> "Истекло время ожидания запроса"
        429 -> "Слишком много запросов"
        500 -> "Внутренняя ошибка сервера"
        502 -> "Ошибка шлюза"
        503 -> "Сервис временно недоступен"
        504 -> "Превышено время ожидания шлюза"
        else -> if (code in 400..499) "Ошибка запроса" else "Ошибка сервера"
    }

    private fun defaultDescRu(code: Int): String = when (code) {
        400 -> "Сервер не смог обработать запрос из-за неверных параметров или формата данных."
        401 -> "Для просмотра этой страницы необходимо войти в учётную запись."
        403 -> "У вашей учётной записи недостаточно прав для просмотра этого раздела или объекта."
        404 -> "Запрошенная страница, задача или проект не найдены либо были перемещены."
        405 -> "Используемый HTTP-метод недопустим для данного адреса."
        429 -> "Вы отправили слишком много запросов подряд. Подождите немного и повторите попытку."
        500 -> "На стороне сервера произошла непредвиденная ошибка. Попробуйте обновить страницу."
        502, 503, 504 -> "Сервер или связанный сервис временно не отвечает. Повторите попытку чуть позже."
        else -> if (code in 400..499) "Проверьте адрес или параметры запроса и повторите попытку." else "Повторите попытку позже или обратитесь к администратору."
    }

    private fun renderErrorHtml(code: Int, path: String): String {
        val isServerError = code >= 500
        val safePath = HtmlUtils.htmlEscape(path)
        val title = HtmlUtils.htmlEscape(defaultTitleRu(code))
        val desc = HtmlUtils.htmlEscape(defaultDescRu(code))
        val badgeClass = if (isServerError) "badge-danger" else "badge-warning"
        val categoryLabel = if (isServerError) "SERVER ERROR" else "CLIENT ERROR"
        val illustration = if (isServerError) {
            """
            <svg viewBox="0 0 220 96" class="err-svg" aria-hidden="true">
              <rect x="20" y="18" width="66" height="60" rx="4" class="svg-box"/>
              <line x1="32" y1="34" x2="74" y2="34" class="svg-line"/>
              <line x1="32" y1="48" x2="64" y2="48" class="svg-line"/>
              <circle cx="34" cy="64" r="3.5" class="svg-danger"/>
              <rect x="134" y="18" width="66" height="60" rx="4" class="svg-box"/>
              <line x1="146" y1="34" x2="188" y2="34" class="svg-line"/>
              <line x1="146" y1="48" x2="178" y2="48" class="svg-line"/>
              <circle cx="148" cy="64" r="3.5" class="svg-muted"/>
              <path d="M 86 48 L 103 48" class="svg-dash"/>
              <path d="M 117 48 L 134 48" class="svg-dash"/>
              <path d="M 104 41 L 116 55 M 116 41 L 104 55" class="svg-danger-stroke"/>
            </svg>
            """.trimIndent()
        } else {
            """
            <svg viewBox="0 0 220 96" class="err-svg" aria-hidden="true">
              <rect x="26" y="20" width="70" height="56" rx="4" class="svg-box"/>
              <circle cx="38" cy="34" r="3.5" class="svg-accent"/>
              <line x1="48" y1="34" x2="84" y2="34" class="svg-line"/>
              <line x1="36" y1="50" x2="78" y2="50" class="svg-line"/>
              <rect x="124" y="20" width="70" height="56" rx="4" class="svg-box-dashed"/>
              <text x="159" y="55" text-anchor="middle" class="svg-q">?</text>
              <path d="M 96 48 C 106 48, 114 48, 124 48" class="svg-dash"/>
              <circle cx="96" cy="48" r="3.5" class="svg-port"/>
              <circle cx="124" cy="48" r="3.5" class="svg-port"/>
            </svg>
            """.trimIndent()
        }

        return """
            <!doctype html>
            <html lang="ru">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>$code — $title · ULTasker</title>
              <script>
                (function() {
                  var m = localStorage.getItem('ultasker_theme_v1') || 'system';
                  var dark = m === 'dark' || (m === 'system' && window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches);
                  document.documentElement.setAttribute('data-theme', dark ? 'dark' : 'light');
                })();
              </script>
              <style>
                :root {
                  --bg-app: #eff2f6; --bg-panel: #ffffff; --bg-sidebar: #f4f6f9;
                  --border-subtle: #d6dde6; --border-strong: #adb9ca;
                  --text-primary: #111827; --text-secondary: #4b5563; --text-muted: #788394;
                  --accent: #2563eb; --accent-hover: #1d4ed8; --accent-soft: rgba(37,99,235,0.08);
                  --danger: #dc2626; --danger-text: #b91c1c; --danger-soft: rgba(220,38,38,0.09); --danger-border: rgba(220,38,38,0.32);
                  --warning: #b45309; --warning-text: #a16207; --warning-soft: rgba(180,83,9,0.09); --warning-border: rgba(180,83,9,0.3);
                  --canvas-grid: #cbd3df;
                }
                [data-theme='dark'] {
                  --bg-app: #12151a; --bg-panel: #191d24; --bg-sidebar: #161a20;
                  --border-subtle: #282f3a; --border-strong: #3c4657;
                  --text-primary: #e8edf5; --text-secondary: #9aa5b6; --text-muted: #6c7788;
                  --accent: #3b82f6; --accent-hover: #2563eb; --accent-soft: rgba(59,130,246,0.14);
                  --danger: #ef4444; --danger-text: #f87171; --danger-soft: rgba(239,68,68,0.14); --danger-border: rgba(239,68,68,0.35);
                  --warning: #f59e0b; --warning-text: #fbbf24; --warning-soft: rgba(245,158,11,0.14); --warning-border: rgba(245,158,11,0.35);
                  --canvas-grid: #252c36;
                }
                * { box-sizing: border-box; }
                body {
                  margin: 0; min-height: 100vh; display: flex; align-items: center; justify-content: center; padding: 24px;
                  font-family: -apple-system, BlinkMacSystemFont, 'Inter', 'Segoe UI', Roboto, sans-serif;
                  background-color: var(--bg-app);
                  background-image: radial-gradient(var(--canvas-grid) 1px, transparent 1px);
                  background-size: 18px 18px;
                  color: var(--text-primary);
                }
                .card {
                  width: 100%; max-width: 480px; background: var(--bg-panel);
                  border: 1px solid var(--border-strong); border-radius: 4px;
                  padding: 24px; display: flex; flex-direction: column; gap: 14px;
                  box-shadow: 0 10px 26px rgba(15,23,42,0.12);
                }
                .head { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding-bottom: 12px; border-bottom: 1px solid var(--border-subtle); }
                .brand { font-weight: 700; font-size: 13px; letter-spacing: 0.03em; color: var(--text-secondary); font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
                .badge { display: inline-flex; align-items: center; padding: 2px 7px; border-radius: 3px; font-size: 11px; font-weight: 600; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
                .badge-danger { background: var(--danger-soft); color: var(--danger-text); border: 1px solid var(--danger-border); }
                .badge-warning { background: var(--warning-soft); color: var(--warning-text); border: 1px solid var(--warning-border); }
                .err-svg { width: 220px; height: 96px; margin: 4px auto 0; display: block; }
                .svg-box { fill: var(--bg-sidebar); stroke: var(--border-strong); stroke-width: 1.5; }
                .svg-box-dashed { fill: transparent; stroke: var(--border-strong); stroke-width: 1.5; stroke-dasharray: 4 3; }
                .svg-line { stroke: var(--border-strong); stroke-width: 2; stroke-linecap: round; }
                .svg-dash { fill: none; stroke: var(--accent); stroke-width: 1.8; stroke-dasharray: 4 3; }
                .svg-accent { fill: var(--accent); }
                .svg-danger { fill: var(--danger); }
                .svg-muted { fill: var(--text-muted); }
                .svg-danger-stroke { stroke: var(--danger); stroke-width: 2.2; stroke-linecap: round; }
                .svg-port { fill: var(--bg-panel); stroke: var(--accent); stroke-width: 1.8; }
                .svg-q { fill: var(--text-muted); font-size: 24px; font-weight: 700; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
                .code-row { display: flex; align-items: baseline; gap: 10px; justify-content: center; }
                .code { font-size: 40px; font-weight: 700; line-height: 1; letter-spacing: -0.02em; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
                h1 { margin: 0; font-size: 18px; font-weight: 600; text-align: center; }
                p { margin: 0; font-size: 13.5px; line-height: 1.5; color: var(--text-secondary); text-align: center; }
                .path-box { padding: 6px 10px; border: 1px solid var(--border-subtle); border-radius: 3px; background: var(--bg-sidebar); font-size: 12px; color: var(--text-secondary); font-family: ui-monospace, SFMono-Regular, Menlo, monospace; text-align: center; overflow-wrap: anywhere; }
                .actions { display: flex; align-items: center; justify-content: center; gap: 8px; flex-wrap: wrap; padding-top: 6px; }
                .btn { display: inline-flex; align-items: center; justify-content: center; height: 32px; padding: 0 12px; border-radius: 3px; border: 1px solid var(--border-strong); background: var(--bg-sidebar); color: var(--text-primary); font-size: 13px; font-weight: 500; text-decoration: none; cursor: pointer; }
                .btn:hover { background: var(--bg-app); }
                .btn-primary { background: var(--accent); border-color: var(--accent); color: #ffffff; }
                .btn-primary:hover { background: var(--accent-hover); }
              </style>
            </head>
            <body>
              <main class="card" role="main">
                <div class="head">
                  <span class="brand">ULTASKER</span>
                  <span class="badge $badgeClass">HTTP $code · $categoryLabel</span>
                </div>
                $illustration
                <div class="code-row"><span class="code">$code</span></div>
                <h1>$title</h1>
                <p>$desc</p>
                <div class="path-box">$safePath</div>
                <div class="actions">
                  <a href="/" class="btn btn-primary">На главную</a>
                  <button type="button" class="btn" onclick="history.back()">Назад</button>
                  <button type="button" class="btn" onclick="location.reload()">Обновить</button>
                </div>
              </main>
            </body>
            </html>
        """.trimIndent()
    }
}
