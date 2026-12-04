import com.android.apksig.ApkSigner;

import java.io.File;
import java.io.FileInputStream;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Collections;

/** 以 apksig 函式庫做 v2 簽章（沒有安裝 Android SDK 的 apksigner 時使用）。 */
public class SignApk {
    public static void main(String[] a) throws Exception {
        if (a.length < 6) {
            System.err.println("usage: SignApk <keystore> <storepass> <alias> <keypass> <in.apk> <out.apk>");
            System.exit(2);
        }
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        try (FileInputStream in = new FileInputStream(a[0])) {
            ks.load(in, a[1].toCharArray());
        }
        PrivateKey key = (PrivateKey) ks.getKey(a[2], a[3].toCharArray());
        X509Certificate cert = (X509Certificate) ks.getCertificate(a[2]);
        ApkSigner.SignerConfig sc = new ApkSigner.SignerConfig.Builder("EPUBTOOL", key, Collections.singletonList(cert)).build();
        new ApkSigner.Builder(Collections.singletonList(sc))
                .setInputApk(new File(a[4]))
                .setOutputApk(new File(a[5]))
                .setMinSdkVersion(26)
                .setV1SigningEnabled(false) // minSdk 26：v2 即可，且舊版 apksig 的 v1 不相容新 JDK
                .setV2SigningEnabled(true)
                .build()
                .sign();
        System.out.println("signed: " + a[5]);
    }
}
