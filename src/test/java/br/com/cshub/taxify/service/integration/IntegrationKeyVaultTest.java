package br.com.cshub.taxify.service.integration;

import br.com.cshub.taxify.common.SecretCipher;
import br.com.cshub.taxify.config.IntegrationKeyProperties;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** N2-RN-13 and 15 (CT-N2-12): the stored form of an API key and its fingerprint. Fictitious keys. */
class IntegrationKeyVaultTest {

    private static final String KEY = "chave-ficticia-0001-abcdef";

    static String secret(int seed) {
        byte[] raw = new byte[32];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) (i * seed + 11);
        }
        return Base64.getEncoder().encodeToString(raw);
    }

    private static IntegrationKeyVault vault(String secret, boolean encryption) {
        IntegrationKeyProperties properties = new IntegrationKeyProperties();
        properties.setEncryptionEnabled(encryption);
        return new IntegrationKeyVault(new SecretCipher(secret), properties);
    }

    @Test
    void encryptionOnSealsWithThePrefixAndReadsTheKeyBack() {
        IntegrationKeyVault vault = vault(secret(3), true);

        String stored = vault.seal(KEY);

        assertThat(stored).startsWith("enc:v1:").doesNotContain("abcdef");
        assertThat(Base64.getDecoder().decode(stored.substring("enc:v1:".length()))).isNotEmpty();
        assertThat(vault.open(stored)).isEqualTo(KEY);
        assertThat(vault.seal(KEY)).as("a random IV each time").isNotEqualTo(stored);
    }

    @Test
    void onTheWayBackNothingIsEncrypted() {
        IntegrationKeyProperties properties = new IntegrationKeyProperties();
        properties.setEncryptionEnabled(true);
        properties.setDecryptOnStartup(true);
        IntegrationKeyVault vault = new IntegrationKeyVault(new SecretCipher(secret(3)), properties);

        assertThat(vault.encryptionActive()).isFalse();
        assertThat(vault.seal(KEY)).isEqualTo(KEY);
        assertThat(vault.fingerprint(KEY)).hasSize(64);
    }

    @Test
    void aValueWithoutThePrefixIsReadAsTextEitherWay() {
        assertThat(vault(secret(3), true).open(KEY)).isEqualTo(KEY);
        assertThat(vault(null, false).open(KEY)).isEqualTo(KEY);
        assertThat(vault(null, false).open("  ")).isNull();
    }

    @Test
    void theSwitchOnWithoutTheKeyKeepsTheTextAndNeverStopsTheApplication() {
        IntegrationKeyVault vault = vault("", true);

        assertThat(vault.encryptionActive()).isFalse();
        assertThat(vault.seal(KEY)).isEqualTo(KEY);
        assertThat(vault.fingerprint(KEY)).isNull();
        assertThat(vault.fingerprintAvailable()).isFalse();
    }

    @Test
    void theSwitchOffStoresTextButStillFingerprints() {
        IntegrationKeyVault vault = vault(secret(3), false);

        assertThat(vault.seal(KEY)).isEqualTo(KEY);
        assertThat(vault.fingerprint(KEY)).hasSize(64);
    }

    @Test
    void anEncryptedValueWithoutTheKeyOrWithAnotherKeyIsUnreadable() {
        String stored = vault(secret(3), true).seal(KEY);

        assertThatThrownBy(() -> vault(null, false).open(stored)).isInstanceOf(IntegrationKeyVault.UnreadableKeyException.class);
        assertThatThrownBy(() -> vault(secret(5), true).open(stored)).isInstanceOf(IntegrationKeyVault.UnreadableKeyException.class);
    }

    @Test
    void theFingerprintIsSixtyFourHexOfTheStrippedKeyAndDependsOnTheSecret() {
        IntegrationKeyVault vault = vault(secret(3), true);

        String fingerprint = vault.fingerprint(KEY);

        assertThat(fingerprint).matches("[0-9a-f]{64}");
        assertThat(vault.fingerprint("  " + KEY + " ")).isEqualTo(fingerprint);
        assertThat(vault.fingerprint("chave-ficticia-0002-123456")).isNotEqualTo(fingerprint);
        assertThat(vault(secret(5), true).fingerprint(KEY)).as("another CERT_ENCRYPTION_KEY").isNotEqualTo(fingerprint);
        assertThat(fingerprint).doesNotContain("abcdef");
    }
}
