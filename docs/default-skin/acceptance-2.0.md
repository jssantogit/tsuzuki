# Default Skin 2.0 — roteiro de homologação

Estado: preparado; não equivale a aprovação visual. Baseline de referência da segunda etapa: `139ee806`; registrar o SHA exato do APK testado.
Escopo: Android, tema claro/escuro, sem novos requisitos de catálogo ou de Reader.
A execução em emulador da fixture de navegação não substitui o smoke no aplicativo.

## Pré-condições

- Registrar SHA do APK, versão Android, aparelho, densidade, tema e escala de fonte.
- Conferir manifesto e certificado do APK anterior e do candidato; instalar por cima sem desinstalar. A versão pública continua 1.0 e o contador Android é independente.
- Usar biblioteca e coleções de teste; não apagar dados pessoais para preparar o cenário.
- Registrar cada caso como PASS, FAIL, BLOCKED ou NOT_RUN. Anexar captura/vídeo e log de falha.
- Executar offline quando possível; não repetir corpus live inteiro por uma mudança visual.
- Não declarar aparência aprovada a partir de compilação, teste estático ou fixture sintética.

## Matriz de smoke

| ID | Fluxo | Critério de aceitação |
| --- | --- | --- |
| APK-01 | Atualização sobre instalação | APK ARM64 Release, package `app.tsuzuki`, versão pública `1.0`, versionCode 31 neste candidato (anterior 30), mesmo certificado persistente. Confirmar biblioteca, coleções, configurações e progresso após reinício; Sobre sem rótulo Stable. |
| NAV-01 | Barra em repouso | Quatro ícones centralizados, margens livres, pílula apenas no ícone ativo, sem textos fixos. |
| NAV-02 | Toque e arraste | Uma única pílula compartilhada acompanha continuamente a coordenada horizontal do dedo, inclusive entre destinos; tooltip acompanha gesto, nenhum callback antes de soltar; uma seleção ao soltar. |
| NAV-03 | Cancelamento | Soltar fora, cancelar gesto ou interromper interação não troca aba; pílula desaparece. |
| NAV-04 | Variações | Claro/escuro, tela estreita, fonte ampliada e RTL; sem cortes, saltos de layout ou perda de alvos. Rail apenas se aplicável. |
| HOME-01 | Carregamento | Não exibir vazio definitivo durante busca dos destaques; módulos locais continuam disponíveis. |
| HOME-02 | Sem conteúdo | Mensagem contextual somente quando não houver módulos visíveis após a busca; sem dados fictícios. |
| HOME-03 | Módulos | Hero preservado; pastas compactas com ícone real, card de checkpoint compartilhado com perfil, sem percentual inventado, navegação por ID. |
| SEARCH-01 | Pesquisa | Abrir campo, digitar, limpar, enviar, voltar, preservar resultados e distinção de integração/provedor. No campo expandido, faixa superior exclusivamente para texto, única lupa funcional sem fundo à esquerda na faixa inferior e X ao lado do filtro com pílula à direita; filtro ativo destacado e anunciado pelo leitor de tela. Estado recolhido com uma lupa, sem duplicação. |
| SEARCH-02 | Resultados | Linhas verticais, capa, título destacado, notas reais, filtros de formato e Todos; descoberta conserva carrosséis; sem reordenar dentro de cada formato. Verificar seleção de formato removida quando indisponível e rótulos localizados. |
| LIB-01 | Biblioteca | Grade canônica, capas, pesquisa e filtros; limpar visão não altera dados persistidos. |
| COLL-01 | Coleções | Grade como padrão, alternância para lista persistida após reinício, mesmas IDs, ações e ordenação em ambos os modos; área gráfica distinta de pasta preparada para imagem futura sem imagens inventadas. Criar/editar/duplicar/remover conforme permissões. |
| COLL-02 | Vazio filtrado | Mensagem diferencia ausência de correspondências nos itens carregados; cursor adicional continua acessível. |
| COLL-03 | Filtros avançados | Agrupamentos, rolagem preservada, confirmação de troca de provedor e consulta preservada. |
| COLL-04 | Subtelas | Diretório compacto de pastas agrupado em uma superfície com divisórias sutis e contagem real; ações criam/abrem editores existentes sem alterar o nível de navegação. Seletor segmentado para 2–3 listas curtas e rolável nos demais casos; seleção por ID, grade e cursor preservados. |
| COLL-05 | Editor de listas | Preservar composição aprovada, campos, provedor, ordenação, prévia, transações e filtros avançados; apenas refinar modal numérico e lookup, sem mudar editor principal. |
| COLL-06 | Filtros | Gêneros com pesquisa por termo original e localizado, contagem real, seleção/remover, retorno ao painel e limpar. Lookup com chips separados da área de resultados, primeiro item totalmente visível ao iniciar uma pesquisa, rolagem independente e polaridade intacta. |
| COLL-07 | Avaliação numérica | Trilho fino, controles circulares, escala nativa e passos corretos; limite vazio significa sem restrição quando operador permite, sem preencher 0/100 de forma implícita; presets, limpar, confirmar, cancelar e intervalo inválido preservam contratos. |
| DETAIL-01 | Obra | Cabeçalho, ações, seletores de fonte/edição; sem chevrons decorativos e sem telas paralelas. |
| DETAIL-02 | Adoção | Nome legível, edição/idioma ausentes indicados sem inventar valores; procedência e consentimento mantidos. |
| DETAIL-03 | Editorial | Hero preservado; autoria e publicação agrupadas; datas completas localizadas, datas parciais conservam precisão; gêneros conhecidos localizados sem mudar valores nativos, tags legíveis, expansão integral e retorno à prévia. |
| DETAIL-05 | Avaliações | Tsuzuki Rating primeiro quando disponível/válido; fallback para avaliação real em prioridade existente; +N somente para restantes válidas, expansão/recolhimento com nomes humanos e escalas originais. |
| DETAIL-04 | Capítulos e evidências | Prévia vertical compacta, estados atual/lido/parcial, download, acesso à lista completa, fontes e evidências agrupadas; confirmar edição e fonte somente por ação explícita. |
| READER-01 | Leitura | Título da obra truncado antes do capítulo; capítulo sempre legível no topo. Uma única superfície inferior (proposta B), slider de largura disponível acima e ações distribuídas abaixo: capítulos, anterior, contador atual/total em pílula interna neutra, próximo, Mais. Contador único sem repetir capítulo ou página, inclusive 1/1 sem slider. |
| READER-02 | Controles | Gestos, modos, brilho, recorte, menu de página, seleção de capítulo/fonte e retorno sem perda de posição; abas segmentadas e valores dos sliders legíveis. Jump com campo e botão alinhados, erro abaixo. Nome real da fonte/idioma/grupo quando identificados; fallback localizado neutro, sem atribuição falsa. |
| PROFILE-01 | Perfil | Visitante/autenticado, métricas reais e continuar leitura; nome se disponível, fallback Minha conta, nenhum e-mail no perfil. |
| PROFILE-02 | Conta | E-mail oculto por padrão e revelável somente na administração; sync real, confirmar saída, voltar sem revelar e-mail automaticamente. |
| PROFILE-03 | Acompanhamento | Destino dedicado filtra serviços compatíveis, estado conectado/desconectado independente de integração ativa; contagens singular/plural reais, logotipos dos serviços conectados quando disponíveis, fluxo de credenciais e confirmação preservados; integrações gerais continuam completas. |
| SETTINGS-06 | Providers e integrações | Abas segmentadas, capacidades compactas e legíveis, ações de repositório alinhadas com contagem localizada, expansão de detalhes/fingerprint preservada. Instalação, habilitação, atualização, rollback, remoção e confirmação permanecem independentes das integrações de metadados. Logotipos reais quando verificados; fallback neutro não equivale à homologação do logotipo. |
| SETTINGS-01 | Configurações | Grupos, navegação sem chevrons decorativos, diálogos e ações compartilhadas; seletor inline Sistema/Claro/Escuro preserva preferência e opção AMOLED; verificar seleção, estado desabilitado, fonte ampliada e highlight da busca. |
| SETTINGS-02 | Sync | Estados reais, horário legível, conflitos com ambos os valores e nenhuma escolha automática. |
| SETTINGS-03 | Diagnósticos | Captura/parada/cópia/compartilhamento; confirmar limpeza sem executá-la em dados pessoais. |
| SETTINGS-04 | Limpeza | Seleção por fonte, selecionar/inverter, ação desativada sem seleção; preservar lidos por padrão; cancelar sem excluir. |
| SETTINGS-05 | Backup | Criar/restaurar em ambiente descartável; esquema técnico legível, cópia integral. |

## Terceira auditoria — cabeçalhos e ações contextuais

| ID | Fluxo | Critério de aceitação |
| --- | --- | --- |
| HEADER-01 | Cabeçalho com várias ações | Título centralizado quando a largura real cabe na faixa simétrica; caso contrário, segunda linha alinhada ao início, sem compressão indevida. Botão grade/lista com o mesmo fundo circular dos demais. Testar fonte ampliada, tela estreita e RTL. |
| HELD-01 | Coleções e pastas | Toque abre o item; pressionamento longo abre menu ancorado ao item, sem abrir simultaneamente o editor. Ausência de três pontos por item. Fundo sólido, scrim neutro, pixels efetivamente pintados do item permanecem visíveis na posição original. |
| HELD-02 | Ações e ordenação | Preservar ações permitidas por entidade, confirmação de exclusão/ocultação, duplicação e rotas existentes. Controle de arraste separado quando há múltiplos itens; gesto contextual não inicia reordenação. |
| HELD-03 | Geometria e cancelamento | Menu acima/abaixo conforme espaço, rolagem interna quando necessário, sem cortar ações nas bordas ou atrás de barras. Voltar/toque externo fecha; nova ação não executa duas vezes durante animação. Testar gestos, TalkBack e animação reduzida. |
| MENU-01 | Overflow geral | Popups compartilhados seguem a geometria, animações e linha label-first/icon-trailing portadas do Aria; placa opaca, sem blur. Preservar os menus de ações globais, como importar/exportar e ações da obra. |
| DETAIL-06 | Hero compacto | Reduzir lacunas entre título, gêneros, metadados, avaliação, status e sinopse; preservar imagem, gradiente, informação, ações e expansão de avaliações. |
| COLL-08 | Identidade de editores | Pastas e listas identificadas visualmente por seus respectivos ícones; linhas compactas e ações por toque longo; não alterar o editor principal de listas. |

Portagem de Aria MAIN `35e7a07e`: HeldContextMenu, LongPressOrigin, HeldContextMenuGeometry e NativeCompactOverflowMenu. Adaptações específicas do Tsuzuki: cor sólida, sem Haze, tema Default Skin, limites de chrome do host, rótulos localizados e controle independente de reordenação. Não declarar fidelidade visual homologada sem smoke.

## Quarta auditoria — Reader, pesquisa e disponibilidade

| ID | Fluxo | Critério de aceitação |
| --- | --- | --- |
| DETAIL-07 | Todos os capítulos | Superfície agrupada contínua com cantos nas extremidades, linhas compactas, busca/ordenação, downloads e progresso reais. Preservar identidade e numeração; não inventar capítulos a partir da contagem. |
| DETAIL-08 | Abas disponíveis | Somente capítulos reais habilitam Capítulos; somente fatos renderizáveis habilitam Detalhes. Sem uma das abas, selecionar a disponível. Sem ambas, nenhuma seleção, nenhum painel, texto ou padding reservado abaixo. |
| DETAIL-09 | Atualização progressiva | Contorno animado do seletor exclusivamente durante atualização; conservar dados existentes, não reservar área vazia, não bloquear aba já disponível. Ao terminar, contorno desaparece; redução de movimento usa contorno estático. |
| READER-03 | Navegação | Pílula interna agrupa anterior, contador e próximo, com capítulos e Mais nas extremidades; preservar alvos de toque e estado. |
| READER-04 | Procedência | Fonte ativa corresponde à opção que efetivamente preparou o capítulo, inclusive fallback, troca de capítulo e seleção manual. Idioma e crédito disponíveis sem presumir fonte por alternativa listada. |
| SEARCH-03 | Obras e registros numerados | Naruto exato tem prioridade; famílias numeradas Bangumi em seção secundária expansível quando evidência suficiente. Consulta numérica explícita permanece visível; sem fusão canônica ou exclusão de registros. |

## Evidência e limites

- Gate de compilação Android e gates MangaALL validam seus próprios contratos; não certificam a aparência.
- Suíte independente de apresentação deve usar o SHA fixado na CI e registrar quantidade de testes executados e falhas. Uma falha no extrator de fonte não equivale a regressão visual, mas precisa ser corrigida e reexecutada; não retirar asserções para obter Green.
- A fixture de navegação usa ícones sintéticos: testa interação e geometria, não fidelidade dos ícones reais.
- A CI `default-skin-root-navigation-android.yml` executa somente a classe focalizada.
- A CI `home-hero-offline.yml` cobre regressões de domínio e contratos visuais; registrar resultado do run exato.
- Gerenciador de downloads e catálogo legado: alcance no fluxo atual não confirmado. Não marcar como migrados ou aprovados.
- Gates experimentais do Host são separados; não ocultar falhas nem tratá-los como aprovados.

## Registro mínimo por sessão

- APK/commit, aparelho, Android, tema, escala de fonte e idioma.
- Caso, estado (PASS / FAIL / BLOCKED / NOT_RUN), evidência e observação.
- Primeiro validar fluxos críticos: APK-01, DETAIL-07 a DETAIL-09, READER-03/04, SEARCH-03, NAV-01 a NAV-03, HOME-03, SEARCH-01/02, COLL-04, DETAIL-01/03/04, PROFILE-01/02/03 e READER-01.
- Repetir os cenários afetados em tema claro, escuro e fonte ampliada; registrar RTL separadamente.
- Os casos da matriz permanecem NOT_RUN até existir evidência da execução correspondente.

## Saída

Publicar matriz preenchida com SHA, links de CI e evidência de cada caso crítico. Corrigir falhas agrupadas,
reexecutar somente os gates afetados quando possível e repetir o cenário físico afetado.
Não mesclar MAIN sem autorização.
