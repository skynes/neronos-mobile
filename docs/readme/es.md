<img src="../../NeronOS-Source/app/src/neronos/res/drawable-nodpi/neron_dragon.webp" align="right" width="96" alt="Neron">

# NeronOS Mobile

[English](../../README.md) · [Русский](ru.md) · [简体中文](zh-CN.md) · [Español](es.md) · [Português (Brasil)](pt-BR.md) · [Français](fr.md) · [Deutsch](de.md) · [日本語](ja.md) · [한국어](ko.md) · [हिन्दी](hi.md) · [العربية](ar.md)

NeronOS Mobile es un sistema Android experimental basado en LineageOS. Neron, el asistente de IA, cuenta con una pantalla de inicio y un servicio del sistema para acciones que requieren más permisos de los que tiene una aplicación normal. El dispositivo piloto es el **Google Pixel 8 Pro** (`husky`).

## Funciones principales

| Función | Qué permite hacer |
| --- | --- |
| [Neron Home](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/HomeActivity.java) | Abre un chat o da una orden de voz desde la pantalla de inicio. |
| [Voz sin conexión](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/CommandPhrases.java) | Consulta el nivel de batería o enciende la linterna sin usar un modelo en la nube. [TinyASR · 94 variantes de idioma](../build.md#offline-voice-languages) |
| [NeronSystem](../../NeronOS-Source/system/src/main/java/net/skynes/neronos/system/NeronSystemService.java) | El servicio comprueba la identidad y la firma de la aplicación antes de atender solicitudes con privilegios. |
| [Herramientas MCP](../../neronos-mcp/registry/neronos-tools.json) | Un agente conectado puede consultar la salud de la batería o el estado del Wi-Fi según los permisos que concedas. |
| [Tareas programadas](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/LocalSchedule.java) | Programa comprobaciones periódicas en el teléfono y páusalas, reanúdalas o cancélalas. |
| [IA local o en la nube](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/ScheduledAi.java) | Elige el modelo para una consulta programada. Si falta el modelo local, la consulta no se envía a la nube. |
| [Hands · experimental](../../NeronOS-Source/app/src/neronos/java/com/f2p/neron/classes/device/HandsService.java) | Con tu permiso, el agente puede buscar controles y leer campos en otras aplicaciones. La compatibilidad varía según la aplicación. |

## ¿Por qué un sistema operativo propio?

Una aplicación normal puede decirte **cuánta batería queda**. Para **activar el ahorro de batería** directamente hace falta un permiso del sistema. La ROM se lo concede a NeronSystem, no a la IA. En el flujo con confirmación, el servicio pide tu permiso y comprueba el resultado. Para chatear o usar órdenes de voz no hace falta cambiar de sistema.

## ¿En qué se diferencia NeronOS de AOSP y LineageOS?

- **[AOSP](https://source.android.com/docs/core/architecture)** — Android Open Source Project proporciona la base de Android: el framework, los servicios del sistema y el entorno de ejecución.
- **[LineageOS](https://wiki.lineageos.org/devices/)** — Añade a AOSP sus propias aplicaciones, ajustes y compilaciones para dispositivos concretos.
- **[NeronOS](https://os.neron.one/)** — Añade a LineageOS la pantalla de inicio de Neron, herramientas para agentes y un servicio con privilegios. Si los permisos disponibles bastan, el cliente y el servicio se actualizan por separado sin reinstalar la ROM.

> **Para desarrolladores.** Aquí puedes probar las herramientas y compilar el servicio. El repositorio no incluye el árbol de código de LineageOS, imágenes instalables ni actualizaciones firmadas. Aún no se ofrece soporte para la instalación en teléfonos personales.

## Compila NeronOS para tu dispositivo

1. **Comprueba el modelo.** Busca la variante exacta y el nombre en clave en el [catálogo de NeronOS](https://os.neron.one/devices/) y la [lista de LineageOS](https://wiki.lineageos.org/devices/). Que LineageOS sea compatible no garantiza que ya exista una imagen de NeronOS.
2. **Pide ayuda a un agente.** Pide a [Neron](https://neron.one/), Codex, Claude Code o Grok Bot que adapte y compile NeronOS para tu dispositivo. Usa tu equipo Linux o conecta [Skynes Cloud MCP](https://skynes.cloud/mcp) para alquilar un servidor de compilación. [Ejemplo de solicitud](../build.md#build-for-your-device).
3. **Comparte la compilación.** Publícala en tu propio fork o [envíanosla](../build.md#share-a-community-build) mediante **Issues → New issue → Community build**. Publicaremos las versiones aprobadas tras la revisión.

## Pruebas sin teléfono

Desde la raíz del repositorio, usa **Node.js 24** para ver las herramientas MCP y sus modos de acceso. El comando lee el catálogo local sin conectarse a un teléfono ni a un servidor.

```sh
node --input-type=module -e "import { listPhoneTools } from './neronos-mcp/mcp.mjs'; console.table(listPhoneTools().map(({ name, mode }) => ({ name, mode })))"
```

[Cómo compilar el servicio del sistema o el cliente completo](../build.md#system-only-build)

## Neron-Android y NeronOS

**[Neron-Android](../build.md#full-client)** (`com.f2p.neron`) funciona en Android de fábrica con las API públicas y los permisos del propietario. **NeronOS** combina NeronClient (`net.skynes.neronos`) con NeronSystem (`net.skynes.neronos.system`). Por ejemplo, el cliente puede pedir al servicio que muestre una confirmación antes de cambiar el estado del Wi-Fi. Instalar ambos APK en Android de fábrica no concede privilegios del sistema.

El objetivo es conservar el acceso a las tareas y la memoria al cambiar de lanzador. La interfaz de voz está pensada para una orden a la vez. **Live Connect** es una propuesta de modo de llamada independiente que permitiría compartir la pantalla o la cámara. El control de otras aplicaciones en segundo plano sigue siendo experimental.

En [NeronDrop](https://github.com/skynes/NeronDrop) documentamos nuestra investigación sobre el intercambio de archivos, la transmisión multimedia y la duplicación de pantalla entre dispositivos, incluidos los experimentos con NeronOS.

## Código fuente

- Inicio, voz y acciones locales: [cliente](../../NeronOS-Source/app) · [avatar de dragón](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/avatar/AvatarRenderer.java)
- Permisos y comunicación entre procesos: [contrato AIDL](../../NeronOS-Source/bridge/src/main/aidl/net/skynes/neronos/bridge/INeronSystem.aidl) · [servicio](../../NeronOS-Source/system)
- ROM: [integración con LineageOS](../../NeronOS-Source/lineage) · [herramientas de compilación](../../NeronOS-Source/tools)
- Dispositivos y MCP: [instalador](../../neronos-install) · [registro de herramientas](../../neronos-mcp/registry/neronos-tools.json)

## Contribuciones y licencia

[Guía de contribución](../../CONTRIBUTING.md) · [Notificar una vulnerabilidad en privado](../../SECURITY.md). Algunas notas técnicas e instrucciones están en ruso.

El código original de NeronOS se distribuye bajo [Apache 2.0](../../LICENSE). El código de terceros, los modelos, los recursos gráficos y los componentes de LineageOS tienen sus propias condiciones. Consulta las [dependencias de voz](../../NeronOS-Source/app/src/main/assets/licenses/voice.txt).

## Agradecimientos

Gracias a [@kopenkinda](https://github.com/kopenkinda) por aportar 3.000 dólares estadounidenses en créditos para usar API de inteligencia artificial. Este apoyo nos ayudó a poner en marcha NeronOS y a pulir los detalles del proyecto. 💛
