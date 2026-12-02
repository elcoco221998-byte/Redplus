# RedPlus

App Android que abre YouTube directamente, sin anuncios y con reproducción en segundo plano
(sigue sonando con la pantalla apagada).

**Descarga:** [`release/RedPlus.apk`](release/RedPlus.apk)

## Qué hace

| Función | Cómo |
|---|---|
| Abre YouTube al iniciar | Carga `m.youtube.com` dentro de la app. También abre enlaces de YouTube y lo que compartas desde otras apps. |
| DNS NextDNS solo dentro de la app | Sin VPN. El WebView de RedPlus sale por un proxy interno (127.0.0.1) que resuelve cada dominio con NextDNS (`https://dns.nextdns.io/4e68f6`, DNS-over-HTTPS). El resto del teléfono usa su DNS normal. Si NextDNS bloqueara un dominio imprescindible del video (googlevideo, ytimg...), ese dominio se resuelve con el DNS normal para que el video cargue igual. |
| Bloqueo de anuncios de YouTube | Bloquea peticiones de anuncios dentro de la app, elimina los anuncios de la respuesta del reproductor, oculta banners y salta automáticamente cualquier anuncio de video que se cuele. |
| Segundo plano / pantalla apagada | Servicio en primer plano con notificación (Play/Pausa, Cerrar), WakeLock, WifiLock y controles en la pantalla de bloqueo. |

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
