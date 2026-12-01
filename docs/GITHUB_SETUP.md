# Вход через GitHub и выбор репозитория

В DevSync можно войти через GitHub, создать рабочее пространство по выбранному репозиторию и пригласить команду одноразовым кодом. Для подключения на сервере нужна одна регистрация GitHub App. Вход через GitHub использует Device Flow. Пользователь подтверждает код на `github.com/login/device` в браузере, а сервер получает результат напрямую от GitHub. Публичный адрес сервера и callback для этого сценария не требуются. [Документация Device Flow](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app#using-the-device-flow-to-generate-a-user-access-token)

## Регистрация GitHub App

1. В настройках аккаунта GitHub открой **Developer settings → GitHub Apps → New GitHub App**. Задай уникальное имя и укажи адрес сайта проекта. Например, можно использовать URL публичного репозитория DevSync. [Регистрация GitHub App](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app)
2. Включи **Enable Device Flow**. Оставь включённым **Expire user authorization tokens**. Поля **Callback URL** и **Setup URL** оставь пустыми. **Request user authorization (OAuth) during installation** и **Webhook → Active** оставь выключенными. [Параметры регистрации](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app)
3. В **Repository permissions** достаточно **Metadata → Read-only**. В **Account permissions** установи **Email addresses → Read-only**. Для остальных разрешений подходит **No access**. Метаданные нужны для выбора репозитория, адрес — для проверки подтверждённой основной почты. [Доступные репозитории](https://docs.github.com/en/rest/apps/installations#list-repositories-accessible-to-the-user-access-token), [адреса почты](https://docs.github.com/en/rest/users/emails#list-email-addresses-for-the-authenticated-user)
4. Чтобы авторизоваться могли разработчики из других аккаунтов, выбери **Any account**. Публичность регистрации приложения определяет, кто может его установить и авторизовать. Видимость репозиториев управляется отдельно, а список в DevSync зависит от настроек установки GitHub App и доступа пользователя. [Видимость GitHub App](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/making-a-github-app-public-or-private)
5. После регистрации скопируй **Client ID** для Device Flow. `App slug` — часть адреса `https://github.com/apps/<app-slug>` после `/apps/`. Из неё DevSync строит ссылку установки. [Параметры Device Flow](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app#using-the-device-flow-to-generate-a-user-access-token)
6. На странице GitHub App выбери **Install**, нужный аккаунт и **Only select repositories**. Отметь репозитории, которые должны появиться у создателя рабочего пространства. Установка в организации требует соответствующих прав или одобрения владельца. [Установка GitHub App](https://docs.github.com/en/apps/using-github-apps/installing-a-github-app-from-a-third-party)

## Настройка сервера

На текущем компьютере зарегистрированная [DevsyncAuthApp](https://github.com/apps/devsyncauthapp) уже подключена. Сервер загрузил её Client ID и slug и получил действительный код от GitHub. Шаг настройки ниже нужен при переносе проекта или замене GitHub App.

Один раз выполни из корня проекта, подставив значения своей регистрации:

```powershell
.\scripts\configure-github.ps1 -ClientId '<Client ID>' -AppSlug '<app-slug>'
.\scripts\start-server.ps1
```

Скрипт сохраняет настройки GitHub App в `%LOCALAPPDATA%/DevSync/github-settings.json`. Последующие запуски читают их без дополнительных вопросов. Если сервер уже работает, останови его в терминале через `Ctrl+C` и запусти снова, чтобы он загрузил изменения.

При запуске напрямую через `node server/index.js` задай в окружении этого процесса `GITHUB_APP_CLIENT_ID` и `GITHUB_APP_SLUG`. Эти переменные также можно задать для запуска через PowerShell. GitHub **Client secret**, закрытый ключ и персональный токен доступа для этой интеграции не нужны.

Проверь статус локального сервера:

```powershell
Invoke-RestMethod http://127.0.0.1:3000/status
```

`githubAvailable: true` означает, что сервер загрузил настройки GitHub App. Фактическую авторизацию и список репозиториев проверяет вход через Android.

## Создание пространства и приглашение команды

1. В **Sign in** выбери **Continue with GitHub**. Скопируй код, открой **Open GitHub**, введи код на открывшейся странице и подтверди запрос GitHub App. Затем вернись в DevSync.
2. Выбери репозиторий и нажми **Create workspace**. Список содержит репозитории, доступные пользователю через установки GitHub App. Если список пуст, проверь установку приложения, выбранные репозитории и доступ текущего GitHub аккаунта. [Доступные установки и репозитории](https://docs.github.com/en/rest/apps/installations)
3. В созданном пространстве открой **Choose workspace → Create invitation** и передай код коллеге. Коллега входит через GitHub, выбирает **Join with invite** и вводит код. Сервер принимает действительный код один раз и добавляет коллегу с ролью Developer. Участники с учётной записью DevSync по почте также могут вступить по коду после подтверждения адреса.
4. При повторном входе через тот же GitHub аккаунт нажми **Open my workspaces**, чтобы перейти к своим пространствам.

Если DevSync уже использует этот адрес для входа по почте, продолжай входить в существующий аккаунт по почте. Автоматического объединения аккаунтов нет. Вход через GitHub требует подтверждённой основной почты в аккаунте GitHub.

Приглашение открывает доступ к переписке и данным рабочего пространства в DevSync. Права на репозиторий выдаются отдельно в GitHub. DevSync использует метаданные в режиме чтения и сохраняет идентификатор, название выбранного репозитория и признак приватности. Для получения уведомлений из CI по-прежнему настраивается подписанный webhook.

Код интеграции входит в проект под Apache-2.0. DevSync использует существующие зависимости и обращается к GitHub как к внешнему сервису по условиям API. [Лицензия DevSync](../LICENSE), [условия использования GitHub API](https://docs.github.com/en/site-policy/github-terms/github-terms-of-service#h-api-terms)
