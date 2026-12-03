# RedPlus

App Android con interfaz nativa para ver YouTube sin anuncios y en segundo plano: inicio con
categorías, buscador con sugerencias, pantalla de video con relacionados, mini reproductor y controles propios.

Hecho por **Zeus28**. La APK se genera con GitHub Actions (artefacto `RedPlus-apk`) o con `./gradlew assembleRelease`.

## Qué hace

| Función | Cómo |
|---|---|
| Abre YouTube al iniciar | Carga `m.youtube.com` dentro de la app. También abre enlaces de YouTube y lo que compartas desde otras apps. |
| DNS NextDNS solo dentro de la app | Sin VPN. El WebView de RedPlus sale por un proxy interno (127.0.0.1) que resuelve cada dominio con NextDNS (`https://dns.nextdns.io/4e68f6`, DNS-over-HTTPS). El resto del teléfono usa su DNS normal. Si NextDNS bloqueara un dominio imprescindible del video (googlevideo, ytimg...), ese dominio se resuelve con el DNS normal para que el video cargue igual. |
| Bloqueo de anuncios de YouTube | Bloquea peticiones de anuncios dentro de la app, elimina los anuncios de la respuesta del reproductor, oculta banners y salta automáticamente cualquier anuncio de video que se cuele. |
| Segundo plano / pantalla apagada | El WebView nunca se entera de que la app quedó oculta (así Chrome no pausa el video) y, si algo lo pausa, se reanuda solo. Servicio en primer plano con WakeLock y WifiLock. |
| Controles | Notificación y pantalla de bloqueo con carátula del video, -10s / Play-Pausa / +10s / Cerrar, barra de progreso y botones de audífonos. Pausa sola si se desconectan los audífonos. |
| Mini reproductor | Si sales de un video que se está reproduciendo para buscar otro, sigue sonando en una ventanita (arrastrable). Tócala para volver al video en el mismo segundo; ⏸/▶ y ✕ en la barra. |
| Ajustes (mantén pulsado el ícono › Ajustes, o desde la notificación) | Temporizador de apagado, velocidad 0.5x–2x, repetir video, SponsorBlock (salta patrocinios, autopromoción y recordatorios de suscripción), ventana flotante (PiP) o solo audio al salir, YouTube Music, compartir, estadísticas de anuncios bloqueados. |

## Shield (navegador aparte)

En este mismo repositorio hay un segundo proyecto: **Shield**, un navegador
liviano con anti-fingerprint nativo (sin extensiones), en `browser/`.
Ver [browser/README.md](browser/README.md). Su APK sale del mismo workflow como
artefacto `Shield-navegador-apk`.

## Instalación

1. Descarga `RedPlus.apk` en el celular y ábrelo (permite "instalar apps desconocidas").
2. Abre RedPlus y acepta **notificaciones** y **sin restricción de batería** (ya no pide VPN).
3. Pon un video, apaga la pantalla: sigue sonando.

> Nota: el DNS por sí solo no puede quitar los anuncios de video de YouTube (vienen de los mismos
> servidores que los videos); por eso el bloqueo principal se hace dentro de la app.

## Compilar

```bash
./gradlew assembleRelease   # requiere Android SDK (compileSdk 34)
```

## Firma

Las versiones oficiales se firman con el certificado propio `CN=Zeus28`. La clave (`keystore/zeus28.jks`)
y sus contraseñas (`keystore.properties`) **no** están en el repositorio: guárdalas en un lugar seguro.
Sin ellas la compilación se firma con la clave de depuración.
