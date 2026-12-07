package io.github.xiaowuiot.wusim.core.update;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateSignatureTest {

    @Test
    void signAndVerify() throws Exception {
        KeyPair kp = UpdateSignature.generate();
        Path f = Files.createTempFile("wusim", ".zip");
        Files.writeString(f, "hello");
        String sha = UpdateSignature.sha256(f);
        String sig = UpdateSignature.sign(kp.getPrivate(), "app", "0.0.2", sha);

        assertTrue(UpdateSignature.verify(kp.getPublic(), "app", "0.0.2", sha, sig));
        // 换组件名、换版本、换内容、换密钥都不能通过
        assertFalse(UpdateSignature.verify(kp.getPublic(), "runtime", "0.0.2", sha, sig));
        assertFalse(UpdateSignature.verify(kp.getPublic(), "app", "0.0.1", sha, sig));
        assertFalse(UpdateSignature.verify(kp.getPublic(), "app", "0.0.2", sha.replace('a', 'b'), sig));
        assertFalse(UpdateSignature.verify(UpdateSignature.generate().getPublic(), "app", "0.0.2", sha, sig));
        assertFalse(UpdateSignature.verify(kp.getPublic(), "app", "0.0.2", sha, "not-base64!"));
        Files.delete(f);
    }

    @Test
    void semver() {
        assertTrue(SemVer.compare("0.0.2", "0.0.1") > 0);
        assertTrue(SemVer.compare("0.1.0", "0.0.9") > 0);
        assertTrue(SemVer.compare("1.0.0", "1.0.0-beta.2") > 0);
        assertTrue(SemVer.compare("1.0.0-beta.10", "1.0.0-beta.2") > 0);
        assertTrue(SemVer.compare("v0.2.0", "0.1.9") > 0);
        assertTrue(SemVer.compare("0.0.1", "dev") > 0);
        assertTrue(SemVer.compare("0.0.1", "0.0.1") == 0);
    }
}
