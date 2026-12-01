# ОРЁЛ — Android Messenger

Android-клиент на Kotlin + Jetpack Compose, подключённый к Supabase.

## Уже реализовано в исходниках
- Регистрация по логину и паролю через Edge Function `orel-register`.
- Вход по логину и паролю без номера телефона.
- Сохранение refresh token в `EncryptedSharedPreferences` и восстановление сессии.
- Поиск пользователей по логину.
- Создание личного чата через RPC `create_direct_conversation`.
- Загрузка и отправка сообщений; обновление открытого чата раз в 3 секунды.
- GitHub Actions workflow для сборки debug APK.

## Сборка
Открой проект в Android Studio либо отправь его в отдельный GitHub-репозиторий. Workflow `.github/workflows/android.yml` собирает `app-debug.apk` при push в `main` или вручную через Actions.

## Важно
- Это исходный код, не готовый проверенный APK.
- Google-вход и push-уведомления пока не подключены: для них нужны настройки OAuth/Firebase в аккаунтах владельца.
- Перед публикацией нужно провести сборку и проверить регистрацию, вход и переписку на двух устройствах.
- В приложении используется только публичный Supabase publishable key. Service-role key в Android-код не добавлять.