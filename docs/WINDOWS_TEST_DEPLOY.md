# Тестовый сервер DevSync на Windows

Android обращается к HTTPS-адресу развёрнутого сервера и хранит сессию и кэш отдельно для этого адреса. На Windows Node.js слушает `127.0.0.1:3000`, а Caddy принимает HTTPS на порту 443 и передаёт запросы в API. Для демонстрации в общей сети Wi-Fi можно использовать [стенд на ноутбуке](LAPTOP_SERVER.md).

## Установка на сервер

Склонировать репозиторий на Windows и открыть PowerShell в его корне. Команды для прокси и необходимые права описаны в [инструкции Windows](../deploy/windows/README.md).

1. Выполнить `./deploy/windows/install-runtimes.ps1`. Скрипт скачивает версии Node.js и Caddy, закреплённые в установщике.
2. При необходимости сохранить параметры своей GitHub App через `./scripts/configure-github.ps1`. Для регистрации по почте настроить SMTP отдельно для учётной записи Windows, под которой работает процесс. [GitHub](GITHUB_SETUP.md) · [SMTP](EMAIL_SETUP.md)
3. Запустить `./deploy/windows/start-backend.ps1` и проверить `Invoke-RestMethod http://127.0.0.1:3000/status` из другого терминала.
4. Запустить HTTPS с публичным IP и адресами участников стенда. Для выпуска и продления сертификата публичный TCP `443` должен доходить до Caddy через внешний экран провайдера и Windows Firewall. Первую рабочую область создаёт владелец через вход с разрешённого адреса. Затем команда входит по приглашению. [Сертификаты для IP](https://letsencrypt.org/2026/01/15/6day-and-ip-general-availability/)
5. Проверить `GET /status` по HTTPS со своего устройства. После ответа `status: ok` проверить вход, список репозиториев при подключённом GitHub и отправку сообщения.

Для воспроизводимой сборки APK из корня проекта:

```powershell
.\gradlew.bat assembleDebug "-Pdevsync.apiBaseUrl=https://devsync.example.org/"
```

В команде указать свой HTTPS-адрес. Состояние хранилища нового стенда отделено от существующей локальной переписки. Копию JSON и файл `.secrets-key` резервировать вместе.

Node.js 24.22.3 и Caddy 2.11.9 устанавливаются отдельно от APK. Лицензии и авторство сборок находятся в поставках разработчиков. DevSync использует собственный серверный код под Apache-2.0. [Node.js](https://github.com/nodejs/node/blob/v24.22.3/LICENSE), [Caddy](https://github.com/caddyserver/caddy/blob/v2.11.9/LICENSE).
