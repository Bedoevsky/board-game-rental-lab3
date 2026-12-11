# Лабораторная работа № 5. CI/CD

Проект проката настольных игр из лабораторной работы № 4 уже размещён на GitHub, поэтому для него выбран GitHub Actions. Платформа запускает сборки на своих Linux-раннерах, показывает результаты рядом с коммитами и выдаёт временный токен для публикации в GitHub Container Registry (GHCR).

[Пайплайн в GitHub Actions](https://github.com/Bedoevsky/board-game-rental-lab3/actions/workflows/ci-cd.yml) · [Конфигурация](../.github/workflows/ci-cd.yml)

| Этап | Что происходит |
| --- | --- |
| Сборка и тесты | Три задачи матрицы выполняют `mvn -pl services/<сервис> -am verify` для `booking-service`, `inventory-service` и `pickup-service`. Maven собирает нужные модули и запускает JUnit-тесты. Зависимости Maven кэшируются по POM-файлам. |
| Упаковка | После тестов каждая задача собирает Docker-образ Linux AMD64 через общий `Dockerfile`. Аргумент `SERVICE` выбирает Maven-модуль для конкретного образа и его зависимости. |
| Публикация | После успешного завершения всех трёх задач на push в `main` отдельная задача берёт уже собранный образ `booking-service` из артефакта текущего запуска. В GHCR он получает тег `sha-<полный SHA коммита>`. |

## Настройка

1. В репозитории откройте вкладку **Actions**. Если GitHub Actions отключён, включите его в **Settings → Actions → General**.
2. При push в `main` или при открытии и обновлении Pull Request в `main` пайплайн запускается автоматически. В **Actions → Lab 5 CI/CD → Run workflow** его также можно запустить вручную для проверки сборки и тестов.
3. Право `packages: write` есть только у задачи публикации. Она передаёт автоматически выданный `GITHUB_TOKEN` в `docker login` через стандартный ввод. Добавлять личный токен в репозиторий не требуется. Если пакет с таким именем уже существует, в настройках пакета предоставьте этому репозиторию право записи в **Manage Actions access**.
4. Имя образа видно в сводке задачи публикации и в логе `docker push`. Скопируйте полное имя с тегом и выполните `docker pull <имя:тег>`. Если пакет приватный, для скачивания понадобится войти в GHCR с учётной записью, у которой есть право чтения пакета.

[Инструкция GitHub по публикации образов](https://docs.github.com/en/actions/use-cases-and-examples/publishing-packages/publishing-docker-images).

## Проверка

**Успешный запуск.** Для push в `main` в GitHub Actions должны пройти три задачи CI и задача публикации. В каждой задаче CI проверьте результат Maven и шаг сборки образа. В CD проверьте тег образа и digest, напечатанный командой `docker push`.

**Неуспешный запуск.** В отдельной ветке с именем `codex/lab5-demo-*` временно измените в методе `reservationsAllowAdjacentDatesAndRejectOverlaps` класса `InventoryTest` ожидание для доступности соседних дат с `isTrue()` на `isFalse()` и отправьте коммит в эту ветку. Падение теста видно в шаге **Build and run unit tests** задачи **CI / inventory-service**. Следующий шаг сборки её образа пропускается, остальные задачи CI продолжают работу, итог всего запуска — ошибка. Публикация разрешена только после успешных проверок на push в `main`.

[Команды для локальной проверки](../README.md).

## Результаты прогонов

В [успешном прогоне на `main`](https://github.com/Bedoevsky/board-game-rental-lab3/actions/runs/47656972480) прошли все три задачи CI. [Журнал публикации](https://github.com/Bedoevsky/board-game-rental-lab3/actions/runs/47656972480/job/146105782539) подтвердил загрузку образа со следующим тегом и digest:

```text
ghcr.io/bedoevsky/board-game-rental-lab3-booking-service:sha-959e50befad6b957abc4e14b5af5060ca18157c4
sha256:dbab1c39a8819fbbe2794c05df57755cbb5b360865bbcd20f1ccb7f32cbd3140
```

В [демонстрационном прогоне](https://github.com/Bedoevsky/board-game-rental-lab3/actions/runs/47656975762) тест с намеренно изменённым ожиданием остановил сборку образа инвентаря. Бронирование и выдача прошли CI, публикация была пропущена. Из [журнала инвентаря](https://github.com/Bedoevsky/board-game-rental-lab3/actions/runs/47656975762/job/146105554728):

```text
[ERROR] Tests run: 3, Failures: 1, Errors: 0, Skipped: 0
[INFO] BUILD FAILURE
```
