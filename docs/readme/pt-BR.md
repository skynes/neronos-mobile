<img src="../../NeronOS-Source/app/src/neronos/res/drawable-nodpi/neron_dragon.webp" align="right" width="96" alt="Neron">

# NeronOS Mobile

[English](../../README.md) · [Русский](ru.md) · [简体中文](zh-CN.md) · [Español](es.md) · [Português (Brasil)](pt-BR.md) · [Français](fr.md) · [Deutsch](de.md) · [日本語](ja.md) · [한국어](ko.md) · [हिन्दी](hi.md) · [العربية](ar.md)

O NeronOS é um sistema Android experimental baseado no LineageOS. O Neron, assistente de IA, tem uma tela inicial e um serviço do sistema para ações que exigem permissões além das disponíveis a um aplicativo comum. O aparelho piloto é o **Google Pixel 8 Pro** (`husky`).

## Principais recursos

| Recurso | O que ele faz |
| --- | --- |
| [Neron Home](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/HomeActivity.java) | Abra uma conversa ou dê um comando de voz na tela inicial. |
| [Voz sem internet](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/CommandPhrases.java) | Consulte o nível da bateria ou ligue a lanterna sem usar um modelo na nuvem. [TinyASR · 94 variantes de idioma](../build.md#offline-voice-languages) |
| [NeronSystem](../../NeronOS-Source/system/src/main/java/net/skynes/neronos/system/NeronSystemService.java) | O serviço verifica a identidade e a assinatura do aplicativo antes de atender a solicitações privilegiadas. |
| [Ferramentas MCP](../../neronos-mcp/registry/neronos-tools.json) | Um agente conectado pode consultar a saúde da bateria ou o estado do Wi-Fi dentro das permissões concedidas. |
| [Tarefas agendadas](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/LocalSchedule.java) | Agende verificações periódicas no celular. Você pode pausar, retomar ou cancelar as tarefas. |
| [IA local ou na nuvem](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/ScheduledAi.java) | Escolha o modelo para uma consulta agendada. Se o modelo local não estiver instalado, a consulta não será enviada à nuvem. |
| [Hands · experimental](../../NeronOS-Source/app/src/neronos/java/com/f2p/neron/classes/device/HandsService.java) | Com sua permissão, o agente pode encontrar controles e ler campos em outros aplicativos. O suporte varia conforme o aplicativo. |

## Por que um sistema operacional próprio?

Um aplicativo comum pode dizer **quanta carga resta**. Para **ativar a economia de bateria** diretamente, é necessária uma permissão do sistema. A ROM concede essa permissão ao NeronSystem, não à IA. No fluxo com confirmação, o serviço pede sua autorização e verifica o resultado. Não é preciso trocar de sistema só para conversar ou usar comandos de voz.

## Qual é a diferença entre NeronOS, AOSP e LineageOS?

- **[AOSP](https://source.android.com/docs/core/architecture)** — O Android Open Source Project fornece a base do Android: framework, serviços do sistema e ambiente de execução.
- **[LineageOS](https://wiki.lineageos.org/devices/)** — Acrescenta ao AOSP aplicativos e configurações próprios, além de compilações para modelos específicos.
- **[NeronOS](https://os.neron.one/)** — Acrescenta ao LineageOS a tela inicial do Neron, ferramentas para agentes e um serviço privilegiado. Se as permissões disponíveis forem suficientes, o cliente e o serviço podem ser atualizados separadamente sem reinstalar a ROM.

> **Para desenvolvedores.** Você pode testar as ferramentas e compilar o serviço. Este repositório não inclui a árvore de código do LineageOS, imagens prontas para instalação nem atualizações assinadas. Ainda não há suporte à instalação em celulares pessoais.

## Compile o NeronOS para seu dispositivo

1. **Confira o modelo.** Procure a variante exata e o codinome no [catálogo do NeronOS](https://os.neron.one/devices/) e na [lista do LineageOS](https://wiki.lineageos.org/devices/). O suporte do LineageOS não garante que já exista uma imagem do NeronOS.
2. **Peça ajuda a um agente.** Peça ao [Neron](https://neron.one/), Codex, Claude Code ou Grok Bot para adaptar e compilar o NeronOS para seu aparelho. Use seu computador Linux ou conecte o [Skynes Cloud MCP](https://skynes.cloud/mcp) para alugar um servidor de compilação. [Exemplo de pedido](../build.md#build-for-your-device).
3. **Compartilhe a compilação.** Publique no seu próprio fork ou [envie para nós](../build.md#share-a-community-build) em **Issues → New issue → Community build**. Publicaremos as versões aprovadas após a análise.

## Teste sem celular

Na raiz do repositório, use o **Node.js 24** para listar as ferramentas MCP e seus modos de acesso. O comando lê o catálogo local sem se conectar a um celular ou servidor.

```sh
node --input-type=module -e "import { listPhoneTools } from './neronos-mcp/mcp.mjs'; console.table(listPhoneTools().map(({ name, mode }) => ({ name, mode })))"
```

[Como compilar o serviço do sistema ou o cliente completo](../build.md#system-only-build)

## Neron-Android e NeronOS

O **[Neron-Android](../build.md#full-client)** (`com.f2p.neron`) roda no Android de fábrica com APIs públicas e permissões concedidas pelo proprietário. O **NeronOS** combina o NeronClient (`net.skynes.neronos`) com o NeronSystem (`net.skynes.neronos.system`). Por exemplo, o cliente pode pedir ao serviço que exiba uma confirmação antes de ativar ou desativar o Wi-Fi. Instalar os dois APKs no Android de fábrica não concede privilégios de sistema.

O objetivo é manter as tarefas e a memória acessíveis ao trocar de launcher. A interface de voz foi pensada para um comando por vez. O **Live Connect** é uma proposta de modo de chamada separado, com compartilhamento opcional da tela ou da câmera. O controle de outros aplicativos em segundo plano ainda é experimental.

Em [NeronDrop](https://github.com/skynes/NeronDrop), documentamos nossas pesquisas sobre compartilhamento de arquivos, transmissão de mídia e espelhamento de tela entre dispositivos, incluindo experimentos no NeronOS.

## Código-fonte

- Tela inicial, voz e ações locais: [cliente](../../NeronOS-Source/app) · [avatar de dragão](../../NeronOS-Source/app/src/neronos/java/net/skynes/neronos/avatar/AvatarRenderer.java)
- Permissões e comunicação entre processos: [contrato AIDL](../../NeronOS-Source/bridge/src/main/aidl/net/skynes/neronos/bridge/INeronSystem.aidl) · [serviço](../../NeronOS-Source/system)
- ROM: [integração com LineageOS](../../NeronOS-Source/lineage) · [ferramentas de compilação](../../NeronOS-Source/tools)
- Dispositivos e MCP: [instalador](../../neronos-install) · [registro de ferramentas](../../neronos-mcp/registry/neronos-tools.json)

## Contribuições e licença

[Guia de contribuição](../../CONTRIBUTING.md) · [Relatar uma vulnerabilidade em particular](../../SECURITY.md). Algumas notas técnicas e instruções estão em russo.

O código original do NeronOS usa a licença [Apache 2.0](../../LICENSE). Código de terceiros, modelos, recursos gráficos e componentes do LineageOS têm termos próprios. Consulte as [dependências de voz](../../NeronOS-Source/app/src/main/assets/licenses/voice.txt).

## Agradecimentos

Agradecemos a [@kopenkinda](https://github.com/kopenkinda) pela contribuição de US$ 3.000 em créditos para o uso de APIs de inteligência artificial. Esse apoio nos ajudou a tirar o NeronOS do papel e a aprimorar os detalhes do projeto. 💛
