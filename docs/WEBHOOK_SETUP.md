# Настройка webhook в DevSync

В **Integrations** нажми **Add webhook**, выбери провайдера и общий канал. Создание, замена секрета, пробная доставка и удаление доступны администратору и Team Lead. Скопируй полный URL и секрет из карточки. Секрет доступен сразу после создания или замены.

## Проверка на ноутбуке

Нажми **Send test** в карточке настройки. В канале появится **DevSync test delivery**, а время проверки отобразится в Integrations. Тест подтверждает, что сервер принимает подписанное событие и записывает сообщение в выбранный канал. Поле входящей доставки обновляется при получении события от внешней системы.

На стенде Wi-Fi URL ведёт на частный адрес ноутбука. Чтобы GitHub.com или GitLab.com могли доставлять события, разверни DevSync по доступному им HTTPS-адресу с доверенным сертификатом.

## GitHub

В репозитории открой **Settings → Webhooks → Add webhook**. В поле **Payload URL** вставь URL DevSync, установи **Content type** в `application/json` и вставь секрет в **Secret**. Выбери события **Pushes** или **Workflow runs**. Оставь проверку SSL включённой. Первую доставку можно посмотреть в **Recent deliveries**. [Создание webhook в GitHub](https://docs.github.com/en/webhooks/using-webhooks/creating-webhooks)

При событии **Workflow runs** сервер читает `workflow_run.html_url`. Если поле указывает на конкретный запуск в GitHub Actions, в сообщении появляется кнопка **Open run on GitHub**. Для просмотра закрытого репозитория понадобится доступ к нему на GitHub.

## GitLab

В проекте открой **Settings → Webhooks → Add new webhook**. Заполни URL и **Secret token** значением из DevSync. Для результатов сборки выбери **Pipeline events** или **Job events**. Оставь проверку SSL включённой. GitLab передаёт совместимый секрет в `X-Gitlab-Token`. [Настройка webhook в GitLab](https://docs.gitlab.com/user/project/integrations/webhooks/)

Для подписанных доставок на GitLab 19+ скопируй **GitLab API signing token** в поле `signing_token` при настройке через Project Webhooks API. DevSync проверяет идентификатор, время и подпись исходного тела по Standard Webhooks. [GitLab Project Webhooks API](https://docs.gitlab.com/api/project_webhooks/#add-a-project-webhook)

## Generic

Отправляй JSON через `POST` на URL интеграции. Пример тела `{"text":"Build passed","status":"passed"}`. Задай уникальный `X-Delivery-Id` длиной от 1 до 128 букв, цифр, дефисов или подчёркиваний. В `X-Hub-Signature-256` передай `sha256=` и шестнадцатеричную HMAC-SHA256 подпись именно тех байтов тела, которые уходят в запросе. Ключом служит секрет DevSync. Для повтора одной доставки используй тот же идентификатор и те же байты.

Для диагностики `401` означает неверную подпись или секрет. `404` означает, что по этому URL нет активной интеграции. `409` означает, что идентификатор доставки уже использовался с другим телом. После замены секрета обнови его у отправителя.
