# Testes do backend

## Banco descartável (MySQL 8.4, igual ao da EC2)

```bash
scripts/test/test-mysql.sh start <seu-nome> <porta>     # ex.: start ana 3405
export DB_HOST=localhost DB_PORT=<porta> DB_USER=root DB_PASSWORD=root DB_NAME=taxify_test
# ... testes ...
scripts/test/test-mysql.sh stop <seu-nome>
```

Os testes de banco só rodam com `DB_HOST=localhost` (ou `127.0.0.1`) e conferem a URL JDBC. Nunca aponte para a EC2.

## Qual comando usar

| Quando | Comando | Precisa do banco? |
|---|---|---|
| Durante o desenvolvimento (área mexida) | `./mvnw -q test -Dtest='NomeTest,Outro*Test'` | só se a classe for de integração |
| Só os rápidos (sem banco e sem contexto Spring) | `./mvnw test -Pfast` | não |
| Só os de integração (banco e contexto Spring) | `./mvnw test -Pintegration` | sim |
| Suíte completa (1ª revisão, antes do deploy, mudança transversal) | `./mvnw test` | sim |

- `./mvnw test` sem perfil continua rodando **tudo**.
- Referência (2026-11-28, MySQL 8.4 descartável): `-Pfast` 1.244 testes em ~1,5 min; suíte completa 1.482 testes em
  ~17 min. Quase metade da completa são `RecoveryAndSyncQueueIntegrationTest` e `FiscalXmlSyncQueueIntegrationTest`
  (fila da SIEG com 300 empresas) e as migrations sobre dados existentes.
- `-Pfast` equivale a `-DexcludedGroups=integration`; `-Pintegration` a `-Dgroups=integration`.
- Grave o log com nome único: `./mvnw test > target/<feature>-full.log 2>&1`.

## Como um teste vira "de integração"

- **Teste com Spring** (`@SpringBootTest`): use `@TaxifySpringBootTest` (`src/test/java/br/com/cshub/taxify/support`).
  Ela já traz a tag `integration`, a condição `DB_HOST=localhost`, o MockMvc e as propriedades comuns (todos os
  agendadores desligados e os XMLs em `target/`). Para HTTP real: `@TaxifySpringBootTest(webEnvironment = RANDOM_PORT)`.
- **Teste de banco sem Spring** (migrations, JDBC direto): use `@IntegrationTest`.
- O `TestTaggingGuardTest` (roda no `-Pfast`) falha se uma classe com `@SpringBootTest` ou com condição em
  `DB_HOST`/`DB_NAME`/`QA_PERF` ficar sem a tag.

## Contexto Spring compartilhado

O Spring guarda um contexto por configuração distinta, e cada um sobe em ~5 s e segura um pool de conexões (o cache
guarda no máximo 8: `src/test/resources/spring.properties`). Para reaproveitar:

- Use só `@TaxifySpringBootTest`. As classes sem nada próprio dividem um contexto (um por `webEnvironment`).
- Só declare o que é **diferente** do comum, com `@TestPropertySource(properties = {...})` (vence as comuns). Qualquer
  diferença (propriedade, `@TestConfiguration` aninhada, `@MockitoBean`, `@MockitoSpyBean`, `@DirtiesContext`) cria um
  contexto só da classe: use quando o teste precisa (relógio fixo, e-mail gravado, SIEG simulado), não por hábito.
- Não copie a lista de "agendadores desligados" para a classe: ela já está na anotação.
- A ordem das classes (`junit-platform.properties` → `SharedContextClassOrderer`) roda primeiro os rápidos e depois
  os de integração com as classes do contexto compartilhado lado a lado.
