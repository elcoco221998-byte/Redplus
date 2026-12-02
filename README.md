# RedPlus

App Android que abre YouTube directamente, sin anuncios y con reproducción en segundo plano
(sigue sonando con la pantalla apagada).

**Descarga:** [`release/RedPlus.apk`](release/RedPlus.apk)

## Qué hace

| Función | Cómo |
|---|---|
| Abre YouTube al iniciar | Carga `m.youtube.com` dentro de la app. También abre enlaces de YouTube y lo que compartas desde otras apps. |
| DNS NextDNS automático | Al abrir la app pide **una sola vez** permiso de "VPN". Es una VPN local que solo envía las consultas DNS, cifradas (DNS-over-TLS), a `4e68f6.dns.nextdns.io`. El resto del tráfico no pasa por ella. |
| Bloqueo de anuncios de YouTube | Bloquea peticiones de anuncios dentro de la app, elimina los anuncios de la respuesta del reproductor, oculta banners y salta automáticamente cualquier anuncio de video que se cuele. |
| Segundo plano / pantalla apagada | Servicio en primer plano con notificación (Play/Pausa, Cerrar), WakeLock, WifiLock y controles en la pantalla de bloqueo. |

## Instalación

1. Descarga `RedPlus.apk` en el celular y ábrelo (permite "instalar apps desconocidas").
2. Abre RedPlus y acepta: **conexión VPN** (para el DNS), **notificaciones** y **sin restricción de batería**.
3. Pon un video, apaga la pantalla: sigue sonando.

> Nota: el DNS por sí solo no puede quitar los anuncios de video de YouTube (vienen de los mismos
> servidores que los videos); por eso el bloqueo principal se hace dentro de la app.

## Compilar

```bash
./gradlew assembleRelease   # requiere Android SDK (compileSdk 34)
```
