# Verificação de e-mail opcional (SES em sandbox)

Nota curta, sem spec do PO (pedido do Tony, 2026-11-30): "o SES ainda está em sandbox, então desative as validações do
e-mail para criar login e cadastro, e os disparos, por enquanto".

## Chave

`TAXIFY_SIGNUP_EMAIL_VERIFICATION_REQUIRED` (`taxify.saas.signup-email-verification-required`), padrão `true` =
comportamento anterior idêntico. Em `application.yaml` e `docker-compose.yml`. Os disparos continuam com
`TAXIFY_MAIL_PROVIDER=LOG` (não envia nada; padrão).

## Regras com a chave em `false`

- **EV-RN-01 Cadastro:** o teste (TRIAL) começa no `POST /signup`, com os mesmos eventos e datas do clique no link
  (`EMAIL_VERIFIED` e `TRIAL_STARTED`; lógica única em `EmailVerificationService#startTrial`). Não gera token nem envia
  e-mail. Resposta 201: `{status: "TRIAL", verificationHours, verificationRequired: false}`. Com `true`:
  `{status: "PENDING_VERIFICATION", verificationHours, verificationRequired: true}`. O front, com `false`, vai direto ao login.
- **EV-RN-02 Login:** não bloqueia por e-mail não verificado (nem `CredentialsExpiredException` nem `pendingVerification`).
  Nenhum outro bloqueio muda (escritório bloqueado, somente leitura, etc.).
- **EV-RN-03 Conta antiga pendente:** o login é liberado e o teste começa no 1º login
  (`releasePendingWithoutVerification`: trava a linha, só mexe em quem ainda está pendente, idempotente). Mesmos eventos e prazo
  contado do dia do login.
- **EV-RN-04 Expurgo:** `UnverifiedSignupPurge` não apaga nada (retorna 0).
- **EV-RN-05 Reenvio:** `POST /signup/resend` continua 202 e não emite link nem envia.
- **EV-RN-06 "Esqueci a senha":** a conta pendente deixa de ser pulada (já pode logar). Com o provider LOG o link é
  gerado e só registrado em log: ninguém recebe o e-mail, então a recuperação de senha **não funciona na prática** até
  o SES sair do sandbox; a resposta continua 202 e sem erro.
- **EV-RN-07 Antiabuso:** limite de cadastros por IP e aceite dos termos não mudam.

## Aviso operacional

Nunca ligar `TAXIFY_MAIL_LOG_BODY=true` em produção com esta chave em `false`: o provider LOG passaria a registrar o corpo
dos e-mails, e o log mostraria os links de redefinição de senha (quem lê o log poderia tomar a conta).

## Disparos com LOG

`LogMailSender` nunca lança. Todos os remetentes (verificação, aviso do fim do teste, senha alterada, reset de senha,
alertas de pendência, contratação, alerta de NSU) já envolvem o envio em `try/catch`: nada falha nem trava. Efeito
colateral: os avisos agendados (fim do teste, alertas de pendência) ficam marcados como enviados sem ninguém receber.

## Voltar ao normal

`TAXIFY_SIGNUP_EMAIL_VERIFICATION_REQUIRED=true` e `TAXIFY_MAIL_PROVIDER=SES`. Contas criadas no modo `false` já
nascem em TRIAL e seguem normais.
