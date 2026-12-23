# Group Tour experiment · #65

Групповое прослушивание входит в основной подписанный APK. Сервер работает на телефоне ведущего в пределах его защищённой точки доступа. Виртуальные тесты используют Android 16 и локальное соединение. Обнаружение точки и доступность сервера на конкретной прошивке HyperOS требуют отдельной проверки.

## Проверка без ключа и оплаты

1. На телефоне ведущего включите **Portable hotspot** с паролем. Обычный Wi-Fi на нём можно выключить. Для Live нужен интернет, например мобильные данные. Для самой проверки интернет не нужен.
2. На телефоне ведущего откройте «Окей, Лайв» → «Слушать группой». Окно обновляется автоматически, даже если на момент запуска приложения телефон был подключён к обычному Wi-Fi. Можно включить раздачу через шторку и вернуться. Дождитесь локального адреса и нажмите «Включить». До этого сервер не запускается. Держите экран открытым для проверки без Live.
3. Подключите телефоны слушателей к этой сети и отсканируйте QR-код. Если сканер не открывает ссылку, введите её полностью, включая http:// и завершающий слеш. В Chrome или Safari нажмите «Начать слушать». Наденьте наушники.
4. На телефоне ведущего закройте QR-код. Проверьте счётчик и нажмите «Проверить звук». Гости услышат два негромких тона. Проверьте локальную громкость, отключение звука, повторное подключение и остановку трансляции. Старая ссылка перестанет работать. Новый запуск выдаёт другую ссылку.
5. Если страницы нет, убедитесь, что телефоны остались в сети ведущего, адрес совпадает со шлюзом Wi-Fi и браузеру разрешена локальная сеть. Некоторые точки блокируют доступ к самому ведущему. Не открывайте порт в интернет. Если точка доступа временно пропала, верните её с прежним адресом. Браузер повторит подключение сам. При постоянной смене IP остановите трансляцию и пригласите группу заново. Если при блокировке нет звука, оставьте страницу открытой и экран включённым.

## Прогулка с Live

Обычная оплата Live и действующие настройки поиска сохраняются. Чтобы работать с выключенным экраном, включите фоновое прослушивание и разрешите уведомления. У гостей нет ключей или сеансов Live. Разговор открывает ведущий или автоэкскурсия. В ожидании команда «Окей, Лайв» распознаётся локально.

Группа слышит гида. Он может повторить ваши слова и упомянуть место или то, что увидел через камеру. Для передачи микрофона выберите «Добавить мой голос» и предупредите присутствующих. Работает только во время активных разговоров. При включении группы личный сеанс закрывается, карточки и отправка GPS отключаются. Для возврата к ним после трансляции запустите Live заново и проверьте настройки. Автоэкскурсия использует GPS на телефоне и встроенные места. Обычная текстовая история Live остаётся у ведущего.

Во время разговора можно сказать «Включи трансляцию» (выбор сети и согласие на экране), «Сколько человек подключено?», «Только голос гида», «Приватный разговор», «Вернись к группе» и «Выключи трансляцию». Подождите подтверждения паузы перед личным вопросом. Команды зависят от расшифровки, несколько уже переданных фрагментов могут доиграть. Для немедленного отключения используйте кнопку. Возврат из приватного режима завершает текущий разговор. Группа услышит гида со следующего сеанса. Для нового вопроса снова скажите «Окей, Лайв».

## ADR · local transport and integration

* The packaged Live WebView keeps its original WebRTC sender and AI audio element. The only additional resource allowed by the request interceptor is an exact GET for the bundled processor. Two mono inputs feed a silent-output AudioWorklet. The microphone input exists only after opt-in. A ScriptProcessor fallback uses the same mixer if WebView cannot load the worklet. No second capture, audio focus request, screen capture, speaker loop or connection to Vosk.
* Average downmix to mono PCM16 at 24 kHz. Pack 50 ms independently, once per group. Each frame has a two-byte big-endian size including the size field. Length 2402 means 1200 raw little-endian samples. Otherwise 50 groups of 24 samples carry a byte width (0–16 bits) and LSB-first zigzag second differences modulo 65536. Predictors start at zero per frame. Only two worklet credits can be outstanding. The script fallback runs on the WebView thread.
* Isolated Kotlin core in `group/GroupSession.kt`. A bounded ServerSocket implementation avoids a server framework and native codec payload. One transient URL with 192 random bits, numeric host and exact GET routes, same-subnet peers, no CORS, no-store, no analytics. The host checks a private Wi-Fi/AP interface against Android-managed networks before binding and during use. Android 16 uses the Wi-Fi downstream reported by TetheringManager and refreshes the available IPv4 addresses while the picker is open. An empty callback is distinct from an unavailable callback. Only if unavailable does the host fall back to unmanaged Wi-Fi interface names. The current upstream, cellular and VPN interfaces are excluded. The host checks the selection again before opening the server and closes sockets if the address disappears. It only rebinds the reserved port on the same verified downstream with the same invitation and original expiry. Interface names and client reachability depend on the OEM. The app cannot verify the hotspot password or guarantee that a given address is reachable. Trusted, password-protected hotspot only. HTTP exposes the link and sound to observers. Revocation cannot erase the link from clipboard/browser history or prevent guest recordings.
* Ten streams, fourteen concurrent requests, 4 KiB request headers, 2 s read budget, 4 h session expiry. Three queued frames per listener with drop-to-latest, writer stall watchdog, no replay. Endpoint `/<token>/audio` sends a one-byte kind (0 waiting, 1 PCM test, 2 packed speech), big-endian generation and elapsed milliseconds (32 bits each), then 0, 3200 or 52–2402 bytes. One small heartbeat per second in gaps. A suspended or delayed listener discards stale data, reconnects at the live edge with bounded backoff and may need a new tap. No microphone, external dependencies or secure-context APIs on the guest.
* `GroupHost` owns the consent, invitation, mode, route guard and lifetime. `LiveWalkActivity` fences call IDs and generations and restricts private context. `LiveSession` adds guidance for group calls. `LiveAudioService` shows the mode and stop action. The 30 s idle close still belongs to Live. Between calls the server stays up. Device removal or Android in-call mode requests privacy. Expiry, teardown, thermal cutoff and explicit stop revoke the session. WebRTC and Android retain audio routing and focus. The experiment does not claim coverage of every VoIP interruption.
* Build delta outside Live includes ZXing for QR, ACCESS_NETWORK_STATE, the isolated package and OAuth return scheme, and CI. The PR test artifact uses `-PgroupTest`, application ID `com.artkashin.aiwalkingguide.group`, debugging disabled and a CI test signature. A later test key may require uninstalling **only** the experimental package. Never uninstall the main guide to install this experiment.

### Reproducible checks for the 24 kHz path

Run `node live/bench_quality.cjs /path/to/speech.wav` with FFmpeg. It checks every reconstructed sample and times only the codec. The desktop test excludes WebView, bridge, radio and speaker delay. Compare alternatives in [#75](https://github.com/artkashin/ai-walking-guide/issues/75). No test audio is committed.

### Два телефона с одним приложением · проект следующего этапа

На оба телефона устанавливается один и тот же APK. В «Слушать группой» выбирают роль устройства. По умолчанию обе роли выполняет один телефон. Слушателю по-прежнему достаточно браузера.

| Роль | Чем управляет | Что остаётся на устройстве |
|---|---|---|
| Гид | Разговор с Live, микрофон, камера, приватная пауза, выбор источников звука и одна упаковка потока | Ключ, поиск и контекст гида |
| Раздача звука | Приём от одного гида, очередь для каждого слушателя, QR-код группы, список подключений, завершение эфира | Срок действия приглашения и адрес сервера |
| Обе роли | Текущая работа на одном телефоне | Звук передаётся в AudioBus без сетевого перехода |

Сеть настраивает человек. Для двух телефонов выгодно включить точку доступа на устройстве раздачи. Гид передаёт ему одну копию потока. При раздаче Wi-Fi с телефона гида каждая копия для слушателя может пройти через точку доступа ещё раз. Внешний роутер также возможен при доступности устройств друг для друга. Текущая версия сервера принимает только локальных клиентов собственной точки доступа. Поддержка общей сети потребует отдельного выбора интерфейса и проверки доступа.

* Run the relay as a separate foreground service within the same app. It needs no microphone or OpenAI key. Forward the packed blocks directly to AudioBus without transcoding.
* Add a private one-time pairing QR for the publisher. Use a separate authenticated TLS channel pinned by that QR, with one active publisher and short reconnect credentials. Keep the existing listener server read-only. Never put publishing rights in the guest URL.
* Fence packets by publisher generation and sequence, discard queued speech on reconnect or privacy pause, and send waiting heartbeats to guests if the publisher disappears. A new publisher must not inherit microphone sharing.
* First measure with 1, 5 and 10 guests. Account for the extra Wi-Fi hop, the upstream radio on the hotspot, LAN isolation, power on both phones and the added latency. Both roles still depend on the hotspot. A second phone can reduce contention on the guide, but cannot repair poor mobile coverage.

### Historical measurements on 16 kHz PCM · 2026-12-23

| Probe | Result | Scope |
|---|---|---|
| PCM browser startup | 788, 354, 409 ms | Desktop Chromium 156.0.8078.79 on loopback |
| MP3 browser startup | 4598, 4329, 4381 ms | Same trials, mono 64 kb/s MP3 and native audio element |
| 440 Hz mic and 880 Hz remote | Both in mixed mode. Guide-only final block measured 0 at 440 Hz and 15491 at 880 Hz | [Chromium tests](https://github.com/artkashin/ai-walking-guide/actions/runs/51337858732), worklet and forced fallback, spectral magnitudes in PCM units |
| Drop and rejoin | New stream and newer samples within 5 s in synthetic test | Desktop browser only, two turns, no extra offer, original mic sender, guest mute and stop |
| JVM unit tests | Passed, including HTTP routes, generation fences, slow queue, ten listeners, expiry, two calls over one connection | [Android build 150](https://github.com/artkashin/ai-walking-guide/actions/runs/51337858750) |
| Android smoke | 59 tests each on API 26 and 35. Includes local consent, synthetic sound, pause and simulated thermal stop | [Emulator matrix](https://github.com/artkashin/ai-walking-guide/actions/runs/51337849236). Loopback injection bypasses physical tethering. See the latest matrix run for API 36 and subsequent route changes |
| Simulated two hours | Two points narrated once each, revisit skipped, two listeners attached across silence | Virtual clock, 3 s steps, real arrival logic and audio bus with synthetic frames. No two-hour radio, browser or battery run |
| APK size | Build 150 was 234,046,401 bytes. Main 148 was 233,289,425 bytes. Difference +756,976 bytes (~0.32%) | Observed packages differ in build type and signing. This is an approximate comparison, with no attribution to a single dependency |

Run `CHROMIUM=/usr/bin/chromium node live/bench_group.cjs` with FFmpeg and Playwright installed. Three paired trials use a synthetic 660 Hz tone. Time runs from player start to the first nonzero audio graph sample. In a Chromium 156 desktop run the original 16 kHz PCM path took 775, 474 and 371 ms. The packed 24 kHz path took 703, 323 and 276 ms. This local startup test does not measure phone latency, battery use or steady-state delay. The MP3 numbers above are historical only.

Reproduce browser checks with `live/test_walk.cjs` and `live/test_group.cjs` as in test-live.yml. The first uses a synthetic WebRTC peer. The second injects distinct local tracks into the actual sender/ontrack code. Android unit, lint and emulator commands are in android.yml and android-ui.yml. No paid keys or live model requests in these checks.

## Field acceptance still open

| Host or guest | Current evidence | Required check |
|---|---|---|
| Redmi Note 13 Pro 5G | Pending | Protected hotspot and concurrent cellular data, app port reachable, network changes, nearby permissions, background, Bluetooth and thermal stop |
| Android Chrome | Pending | Join offline, audio controls, lock, loss and rejoin |
| iOS Safari | Pending | Streaming fetch, autoplay gesture, lock and silent gap recovery |
| 2, then 5 and 10 phones | Pending | Same session, late arrival, individual drop, no interference with host or other guests |

First use test tones. Only use real Live calls after explicit authorization of costs. Record OS, WebView/browser version and headset type. Walk locked for 60 minutes and ideally 2 hours with an early and late stop. Verify mic on/off, no wake audio, private pause, interruption, stop, denied permissions, return from out of range and old URL failure.

Use one physical clock to capture a host source pulse and each headphone output. Measure at least 30 pulses per scenario. Save anonymized CSV rows with scenario, listener index, elapsed milliseconds, delay, inter-listener drift, drops, underruns and recovery from restored connectivity. Separate model delay. Target p50 ≤1 s, p95 ≤2 s and recovery ≤5 s. Report max and unsupported combinations too.

Repeat matched 30–60 minute runs on the same host, separating standby and active duty. Compare A Live alone, B Live plus idle hotspot and C Live plus hotspot plus 2/5/10 listeners. Keep signal, screen, routing and ambient temperature comparable. Record battery %/h or mWh, CPU, RSS, transmitted bytes, temperature and thermal status via Android diagnostics. Compare C vs A and (C−B)/B. Target incremental energy below 20% vs B. Stop at severe heat. Retain only sanitized metrics, never audio, tokens, location or credentials.
