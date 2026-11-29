package br.com.cshub.taxify.support;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The guard of the integration tests accepts only a local MySQL. */
class LocalDatabaseOnlyTest {

    @Test
    void onlyLocalUrls() {
        assertThat(LocalDatabaseOnly.isLocal("jdbc:mysql://localhost:3641/taxify_test")).isTrue();
        assertThat(LocalDatabaseOnly.isLocal("jdbc:mysql://127.0.0.1:3306/taxify_test")).isTrue();
        assertThat(LocalDatabaseOnly.isLocal("jdbc:mysql://localhost.exemplo.test:3306/x")).isFalse();
        assertThat(LocalDatabaseOnly.isLocal("jdbc:mysql://10.0.0.5:3306/taxify")).isFalse();
        assertThat(LocalDatabaseOnly.isLocal("jdbc:mysql://ec2-exemplo.test:3306/taxify")).isFalse();
        assertThat(LocalDatabaseOnly.isLocal(null)).isFalse();
    }
}
