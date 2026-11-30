# Default Skin 2.0 — roteiro de homologação

Estado: preparado; não equivale a aprovação visual. Baseline de referência da segunda etapa: `139ee806`; registrar o SHA exato do APK testado.
Escopo: Android, tema claro/escuro, sem novos requisitos de catálogo ou de Reader.
A execução em emulador da fixture de navegação não substitui o smoke no aplicativo.

## Pré-condições

- Registrar SHA do APK, versão Android, aparelho, densidade, tema e escala de fonte.
- Usar biblioteca e coleções de teste; não apagar dados pessoais para preparar o cenário.
- Registrar cada caso como PASS, FAIL, BLOCKED ou NOT_RUN. Anexar captura/vídeo e log de falha.
- Executar offline quando possível; não repetir corpus live inteiro por uma mudança visual.
- Não declarar aparência aprovada a partir de compilação, teste estático ou fixture sintética.

## Matriz de smoke

| ID | Fluxo | Critério de aceitação |
| --- | --- | --- |
| NAV-01 | Barra em repouso | Quatro ícones centralizados, margens livres, pílula apenas no ícone ativo, sem textos fixos. |
| NAV-02 | Toque e arraste | Pílula com ícone e texto acompanha destino; nenhum callback antes de soltar; uma seleção ao soltar. |
| NAV-03 | Cancelamento | Soltar fora, cancelar gesto ou interromper interação não troca aba; pílula desaparece. |
| NAV-04 | Variações | Claro/escuro, tela estreita, fonte ampliada e RTL; sem cortes, saltos de layout ou perda de alvos. Rail apenas se aplicável. |
| HOME-01 | Carregamento | Não exibir vazio definitivo durante busca dos destaques; módulos locais continuam disponíveis. |
| HOME-02 | Sem conteúdo | Mensagem contextual somente quando não houver módulos visíveis após a busca; sem dados fictícios. |
| HOME-03 | Módulos | Hero preservado; pastas compactas com ícone real, card de checkpoint compartilhado com perfil, sem percentual inventado, navegação por ID. |
| SEARCH-01 | Pesquisa | Abrir campo, digitar, limpar, enviar, voltar, preservar resultados e distinção de integração/provedor. No campo expandido, lupa sem fundo à esquerda, filtro com pílula à direita; filtro ativo destacado e anunciado pelo leitor de tela. |
| SEARCH-02 | Resultados | Linhas verticais, capa, título destacado, notas reais, filtros de formato e Todos; descoberta conserva carrosséis; sem reordenar dentro de cada formato. Verificar seleção de formato removida quando indisponível e rótulos localizados. |
| LIB-01 | Biblioteca | Grade canônica, capas, pesquisa e filtros; limpar visão não altera dados persistidos. |
| COLL-01 | Coleções | Navegar pastas/listas; criar e editar; critérios, provedor, ordenação e prévia coerentes; direção segmentada somente quando houver duas direções suportadas. |
| COLL-02 | Vazio filtrado | Mensagem diferencia ausência de correspondências nos itens carregados; cursor adicional continua acessível. |
| COLL-03 | Filtros avançados | Agrupamentos, rolagem preservada, confirmação de troca de provedor e consulta preservada. |
| COLL-04 | Subtelas | Pastas em linhas; seletor segmentado para 2–3 listas curtas e rolável nos demais casos; seleção por ID, grade e cursor preservados. |
| DETAIL-01 | Obra | Cabeçalho, ações, seletores de fonte/edição; sem chevrons decorativos e sem telas paralelas. |
| DETAIL-02 | Adoção | Nome legível, edição/idioma ausentes indicados sem inventar valores; procedência e consentimento mantidos. |
| DETAIL-03 | Editorial | Hero preservado; autoria e publicação agrupadas; gêneros conhecidos localizados sem mudar valores nativos, tags legíveis, expansão integral e retorno à prévia. |
| DETAIL-04 | Capítulos e evidências | Prévia vertical compacta, estados atual/lido/parcial, download, acesso à lista completa, fontes e evidências agrupadas; confirmar edição e fonte somente por ação explícita. |
| READER-01 | Leitura | Título da obra truncado antes do capítulo; capítulo sempre legível; slider e navegação coerentes; contador atual/total em pílula interna neutra, inclusive capítulo de uma página. |
| READER-02 | Controles | Gestos, modos, brilho, recorte, menu de página, seleção de capítulo/fonte e retorno sem perda de posição; abas segmentadas e valores dos sliders legíveis. |
| PROFILE-01 | Perfil | Visitante/autenticado, métricas reais e continuar leitura; nome se disponível, fallback Minha conta, nenhum e-mail no perfil. |
| PROFILE-02 | Conta | E-mail oculto por padrão e revelável somente na administração; sync real, confirmar saída, voltar sem revelar e-mail automaticamente. |
| PROFILE-03 | Acompanhamento | Destino dedicado filtra serviços compatíveis, estado conectado/desconectado independente de integração ativa; fluxo de credenciais e confirmação preservados; integrações gerais continuam completas. |
| SETTINGS-01 | Configurações | Grupos, navegação sem chevrons decorativos, diálogos e ações compartilhadas; seletor inline Sistema/Claro/Escuro preserva preferência e opção AMOLED; verificar seleção, estado desabilitado, fonte ampliada e highlight da busca. |
| SETTINGS-02 | Sync | Estados reais, horário legível, conflitos com ambos os valores e nenhuma escolha automática. |
| SETTINGS-03 | Diagnósticos | Captura/parada/cópia/compartilhamento; confirmar limpeza sem executá-la em dados pessoais. |
| SETTINGS-04 | Limpeza | Seleção por fonte, selecionar/inverter, ação desativada sem seleção; preservar lidos por padrão; cancelar sem excluir. |
| SETTINGS-05 | Backup | Criar/restaurar em ambiente descartável; esquema técnico legível, cópia integral. |

## Evidência e limites

- Gate de compilação Android e gates MangaALL validam seus próprios contratos; não certificam a aparência.
- A fixture de navegação usa ícones sintéticos: testa interação e geometria, não fidelidade dos ícones reais.
- A CI `default-skin-root-navigation-android.yml` executa somente a classe focalizada.
- A CI `home-hero-offline.yml` cobre regressões de domínio e contratos visuais; registrar resultado do run exato.
- Gerenciador de downloads e catálogo legado: alcance no fluxo atual não confirmado. Não marcar como migrados ou aprovados.
- Gates experimentais do Host são separados; não ocultar falhas nem tratá-los como aprovados.

## Registro mínimo por sessão

- APK/commit, aparelho, Android, tema, escala de fonte e idioma.
- Caso, estado (PASS / FAIL / BLOCKED / NOT_RUN), evidência e observação.
- Primeiro validar fluxos críticos: NAV-01 a NAV-03, HOME-03, SEARCH-01/02, COLL-04, DETAIL-01/03/04, PROFILE-01/02/03 e READER-01.
- Repetir os cenários afetados em tema claro, escuro e fonte ampliada; registrar RTL separadamente.
- Os casos da matriz permanecem NOT_RUN até existir evidência da execução correspondente.

## Saída

Publicar matriz preenchida com SHA, links de CI e evidência de cada caso crítico. Corrigir falhas agrupadas,
reexecutar somente os gates afetados quando possível e repetir o cenário físico afetado.
Não mesclar MAIN sem autorização.
