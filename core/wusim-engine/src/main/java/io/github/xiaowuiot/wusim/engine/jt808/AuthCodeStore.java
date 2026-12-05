package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.wusim.engine.support.PersistentMap;

import java.nio.file.Path;
import java.time.Duration;

/**
 * 鉴权码存档：注册拿到的鉴权码存进数据目录，下次启动直接鉴权，不用每次都注册（真实终端也是这样，注册只做一次）。
 * 几千台车同时注册时不能每拿到一个鉴权码就写一次文件，落盘交给 {@link PersistentMap} 在后台批量做。
 */
public final class AuthCodeStore implements AutoCloseable {

    private static final String FILE_NAME = "auth-codes.properties";

    private final PersistentMap codes;

    public AuthCodeStore(Path dataDir) {
        this.codes = new PersistentMap(dataDir.resolve(FILE_NAME),
                "模拟终端的鉴权码：终端号=鉴权码。删掉某一行，那台车下次启动会重新注册", "鉴权码", Duration.ofSeconds(2));
    }

    public String get(String phone) {
        return codes.get(phone);
    }

    public void put(String phone, String code) {
        codes.put(phone, code);
    }

    public void remove(String phone) {
        codes.remove(phone);
    }

    public Path file() {
        return codes.file();
    }

    @Override
    public void close() {
        codes.close();
    }
}
