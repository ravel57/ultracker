# MCP по HTTPS

Адрес Streamable HTTP задаёт `ULTRACKER_MCP_PUBLIC_URL` (например, `https://tracker.example.com/mcp`). Укажите этот же адрес в `ULTRACKER_MCP_AUDIENCE` и в mapper `ultracker-mcp-audience` клиента Keycloak. Для существующего realm добавьте клиент и области доступа из `keycloak/ultracker-realm.json` через настройки Keycloak. При первом запуске Compose импортирует этот файл. Для локального импорта аудитория клиента равна `http://localhost:8080/mcp`.

Задайте внешний issuer Keycloak в `ULTRACKER_MCP_OIDC_ISSUER` и адрес его JWKS, доступный из контейнера, в `OIDC_JWK_SET_URI`. Зарегистрируйте точный redirect URI выбранного MCP-клиента. OAuth-клиент `ultracker-mcp` использует Authorization Code с PKCE S256. По умолчанию он запрашивает `issues:read`. Клиенты с правом изменений запрашивают дополнительные области доступа.

Укажите для пользователя Keycloak атрибут `ultracker_workspaces` со списком UUID разрешённых пространств. Настраивать этот атрибут должен администратор. ULTracker связывает проверенный `sub` с существующей учётной записью. Если учётная запись создана локально, свяжите её через `ULTRACKER_MCP_OIDC_SUBJECT_BINDINGS` в формате `sub=UUID`. Несколько соответствий разделяются запятыми. Действующие права пользователя на пространство и проект проверяются на каждом запросе.

Прокси должен передавать `Authorization`, `Mcp-Session-Id` и `MCP-Protocol-Version` и обслуживать `/.well-known/oauth-protected-resource/mcp` и `/mcp`. При холодном запуске MCP-сессии создаются заново. Ключи идемпотентности явного создания сохраняются в PostgreSQL. MCP-клиенты с вручную переданным JWT могут продолжать использовать токены канала MCP, выпущенные на действующую аудиторию. При смене аудитории выпустите новые токены для нового адреса.

Проверьте discovery через ответ 401, затем подключитесь Streamable HTTP-клиентом с OAuth. После инициализации проверьте `list_projects`, `get_project_schema` и `search_issues`. Для проверки записи используйте отдельный проект, выданный приложению scope `issues:write` и повтор запроса `create_issue` с тем же `idempotencyKey`.

[Спецификация транспорта MCP](https://modelcontextprotocol.io/specification/2025-06-18/basic/transports) · [Спецификация авторизации MCP](https://modelcontextprotocol.io/specification/2025-06-18/basic/authorization)
