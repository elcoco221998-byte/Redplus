# Shield — navegador liviano con anti-fingerprint nativo

Navegador para Android basado en el motor del sistema (Android System WebView,
que es Chromium/Blink) con un motor anti-fingerprint **dentro del propio
navegador**: no hace falta instalar ninguna extensión.

Paquete: `com.redplus.browser`. Se instala junto a RedPlus, son apps separadas.

## Qué hace, y por qué así

El blindaje se inyecta con `WebViewCompat.addDocumentStartJavaScript`, que
ejecuta el código **al inicio del documento y en todos los marcos**, antes del
primer script de la página. Por eso un sitio nunca llega a ver los valores
reales: cuando su código arranca, las APIs ya están parcheadas.

La idea central es la misma que usa Brave (*farbling*) y es lo que distingue
esto de un script que devuelve valores al azar:

```
semilla = hash(secreto_de_sesión + dominio_del_sitio)
```

- **Estable dentro de un sitio**: el mismo sitio ve siempre la misma huella. Si
  cambiara en cada visita, esa inconsistencia sería, ella sola, una señal de que
  estás escondiendo algo.
- **Distinta entre sitios**: dos sitios no pueden cruzar tus huellas para saber
  que eres la misma persona.
- **Distinta en cada arranque**: al abrir el navegador (o con *Cambiar
  identidad*) todas las huellas pasan a ser otras.

En los datos de poca entropía (núcleos, RAM, plataforma, lista de plugins,
strings de GPU) se hace lo contrario: un valor **fijo e igual para todos los
usuarios**, porque ahí lo que protege es parecerse a la mayoría.

### Qué se protege

| Vector | Qué se hace |
|---|---|
| Canvas 2D | Ruido ±1 en canales sueltos de los píxeles que la página sale a leer (`toDataURL`, `toBlob`, `getImageData`). Se trabaja sobre una copia: lo que se ve en pantalla no cambia. |
| `measureText` | Ancho multiplicado por un factor estable del orden de 1e-4. |
| WebGL / WebGL2 | `UNMASKED_RENDERER/VENDOR` fijos para todos; ruido en `readPixels`; en nivel agresivo la extensión `WEBGL_debug_renderer_info` deja de existir. |
| Audio | Ruido relativo de 1e-7 en `AudioBuffer`, `copyFromChannel` y `AnalyserNode`. Inaudible; rompe el hash. |
| `getBoundingClientRect` / `getClientRects` | Factor estable de ~1e-4: evita deducir fuentes instaladas midiendo texto. |
| Fuentes | `document.fonts.check()` solo responde por las fuentes que trae cualquier Android y por las que cargue la propia página. |
| `performance.now()` | Redondeo a 0,1 ms (equilibrado) o 1 ms (agresivo). |
| navigator | Núcleos, RAM, plataforma, idiomas, `userAgentData` y la lista de plugins del visor de PDF de Chrome (un WebView la devuelve vacía, y eso ya delata que no eres Chrome). |
| Pantalla | Resolución y densidad cuantizadas; en agresivo la pantalla "es" el área visible. |
| Cámara/micrófono | `enumerateDevices` sin etiquetas ni identificadores; en agresivo, lista vacía. |
| WebRTC | Se descartan los candidatos ICE de tipo `host` y con IP privada, y se limpia el SDP local: tu IP local no sale. Opción de desactivar WebRTC del todo. |
| Workers | El blindaje viaja dentro de los `Worker`. Sin esto hay una puerta trasera enorme: medir la huella en un worker, donde nada de lo anterior está puesto. |
| Zona horaria | Forzada a UTC en nivel agresivo (tu zona dice en qué país estás aunque uses VPN). |
| Batería, mandos, voces | Desactivados en nivel agresivo. |
| User-Agent | El del WebView lleva el modelo exacto del teléfono y la marca `wv`. Se sustituye por el UA reducido de Chrome en Android, idéntico para todos los aparatos. |
| Red | Bloqueo de anuncios, rastreadores y servicios de huella (FingerprintJS, iovation, ThreatMetrix…) antes de que se descarguen; cookies de terceros bloqueadas; DNS cifrado (DoH) opcional solo para este navegador, sin VPN. |
| Lista de bloqueo | Lista interna escrita a mano (~130 dominios) más la lista unificada de [StevenBlack](https://github.com/StevenBlack/hosts), que la compilación descarga y **empaqueta dentro de la APK**: no se descarga desde el teléfono, porque eso le avisaría a un servidor cada vez que abres el navegador. |

### Camuflaje

Las librerías de fingerprinting comprueban si las APIs están parcheadas, y
encontrar un parche es **más delator** que la huella original. Por eso toda
función y todo getter reemplazado sigue diciendo `[native code]` con su nombre y
su aridad correctos, y el blindaje no deja ninguna variable global en la página.

## Lo que esto NO puede tapar

Con honestidad por delante: al usar el WebView del sistema hay capas que desde
una app no se pueden tocar.

- **Client Hints** (`Sec-CH-UA`): los manda el propio WebView y pueden no
  coincidir con el User-Agent declarado.
- **Huella de TLS y HTTP/2** (JA3/JA4): la pone la pila de red del sistema.
- **`Accept-Language`**: la pone el WebView con el idioma del proceso. No hay
  API para cambiarla, pero fijando el idioma del proceso antes de crear el
  primer WebView se consigue que mande `en-US` (opción *Pedir las páginas en
  inglés*). Medido con Cover Your Tracks, un `es-US` señala bastante.
- **Tu dirección IP**: para eso hacen falta VPN o Tor, no un navegador.

Cerrar también esas capas exige compilar un Chromium propio con los parches
dentro del motor (como hacen Cromite o Vanadium); eso no se puede hacer con
WebView.

## Comprobarlo

Menú `⋮` › **Comprobar mi huella**: mide canvas, WebGL, audio, workers, pantalla,
fuentes y WebRTC, y avisa si alguna protección falló. El mismo sitio debe dar
siempre lo mismo; tras *Cambiar identidad*, todo distinto.

## Compilar

```bash
./gradlew :browser:assembleRelease
```

La APK sale también de GitHub Actions, como artefacto `Shield-navegador-apk`.

## Créditos

El enfoque de *farbling* por sitio está tomado de [Brave](https://brave.com/privacy-updates/3-fingerprint-randomization/).
El motor de renderizado es el Android System WebView del teléfono.
