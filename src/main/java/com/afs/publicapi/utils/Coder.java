package com.afs.publicapi.utils;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

/*
使用方法： fromXXX -> encode|decode ... -> asXXX();
// 举例：先base64Decode，然后aes解密
String text = Coder.fromBase64(bodyParam.d).aesDecrypt(key, iv).asString();

 */

public class Coder {
    private static final char[] DIGITS_LOWER =
            {'0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'};
    private static final char[] DIGITS_UPPER =
            {'0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'A', 'B', 'C', 'D', 'E', 'F'};

    private static char[] encodeHex(final byte[] data, final char[] toDigits) {
        final int l = data.length;
        final char[] out = new char[l << 1];
        // two characters form the hex value.
        for (int i = 0, j = 0; i < l; i++) {
            out[j++] = toDigits[(0xF0 & data[i]) >>> 4];
            out[j++] = toDigits[0x0F & data[i]];
        }
        return out;
    }

    private static byte[] decodeHex(final char[] data) {
        final int len = data.length;
        if ((len & 0x01) != 0) {
            throw new RuntimeException("Odd number of characters.");
        }
        final byte[] out = new byte[len >> 1];

        // two characters form the hex value.
        for (int i = 0, j = 0; j < len; i++) {
            int f = Character.digit(data[j], 16) << 4;
            if (f == -1) {
                throw new RuntimeException("Illegal hexadecimal character " + data[j] + " at index " + j);
            }
            j++;
            int g = Character.digit(data[j], 16);
            if (g == -1) {
                throw new RuntimeException("Illegal hexadecimal character " + data[j] + " at index " + j);
            }
            f = f | g;
            j++;
            out[i] = (byte) (f & 0xFF);
        }

        return out;
    }

    byte[] data;

    public Coder(String str) {
        data = str.getBytes(StandardCharsets.UTF_8);
    }

    public Coder(byte[] data) {
        this.data = data;
    }

    public static Coder from(byte[] data) {
        return new Coder(data);
    }

    public static Coder from(String str) {
        return new Coder(str);
    }

    public static Coder fromHex(String str) {
        return new Coder(decodeHex(str.toCharArray()));
    }

    public static Coder fromBase64(String str) {
        return new Coder(Base64.getDecoder().decode(str));
    }

    public Coder aesEncrypt(byte[] key, byte[] iv) {
        try {
            validateAesParameters(key, iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            SecretKeySpec keySpec = new SecretKeySpec(key, "AES");
            GCMParameterSpec ivSpec = new GCMParameterSpec(128, iv);
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, ivSpec);
            data = cipher.doFinal(data);
            return this;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public Coder aesEncrypt(String key, String iv) {
        return aesEncrypt(key.getBytes(StandardCharsets.UTF_8), iv.getBytes(StandardCharsets.UTF_8));
    }

    public Coder aesDecrypt(byte[] key, byte[] iv) {
        try {
            validateAesParameters(key, iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            SecretKeySpec keySpec = new SecretKeySpec(key, "AES");
            GCMParameterSpec ivSpec = new GCMParameterSpec(128, iv);
            cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec);
            data = cipher.doFinal(data);
            return this;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public Coder aesDecrypt(String key, String iv) {
        return aesDecrypt(key.getBytes(StandardCharsets.UTF_8), iv.getBytes(StandardCharsets.UTF_8));
    }

    public Coder rsaEncrypt(String pubKeyBase64) {
        try {
            byte[] pubKeyBytes = Base64.getDecoder().decode(pubKeyBase64);
            return rsaEncrypt(pubKeyBytes);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public Coder rsaEncrypt(byte[] publicKey) {

        try {
            RSAPublicKey pubKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(publicKey));
            return rsaEncrypt(pubKey);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public Coder rsaEncrypt(RSAPublicKey pubKey) {
        try {
            Cipher cipher = Cipher.getInstance("RSA");
            cipher.init(Cipher.ENCRYPT_MODE, pubKey);
            data = cipher.doFinal(data);
            return this;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public Coder rsaDecrypt(String priKeyBase64) {
        try {
            byte[] priKeyBytes = Base64.getDecoder().decode(priKeyBase64);
            return rsaDecrypt(priKeyBytes);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public Coder rsaDecrypt(byte[] priKeyBytes) {
        try {
            RSAPrivateKey priKey = (RSAPrivateKey) KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(priKeyBytes));
            return rsaDecrypt(priKey);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public Coder rsaDecrypt(RSAPrivateKey priKey) {
        try {
            Cipher cipher = Cipher.getInstance("RSA");
            cipher.init(Cipher.DECRYPT_MODE, priKey);
            data = cipher.doFinal(data);
            return this;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public Coder hmacSha1(String key) {
        return hmacSha1(key.getBytes(StandardCharsets.UTF_8));
    }

    public Coder hmacSha1(byte[] key) {
        try {
            String algorithm = "HmacSHA1";
            SecretKeySpec signingKey = new SecretKeySpec(key, algorithm);
            Mac mac = Mac.getInstance(algorithm);
            mac.init(signingKey);
            data = mac.doFinal(data);
            return this;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public Coder md5() {
        try {
            MessageDigest messageDigest = MessageDigest.getInstance("MD5");
            messageDigest.reset();
            messageDigest.update(data);
            data = messageDigest.digest();
            return this;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public Coder sha1() {
        try {
            MessageDigest messageDigest = MessageDigest.getInstance("SHA-1");
            messageDigest.reset();
            messageDigest.update(data);
            data = messageDigest.digest();
            return this;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public Coder sha256() {
        try {
            MessageDigest messageDigest = MessageDigest.getInstance("SHA-256");
            messageDigest.reset();
            messageDigest.update(data);
            data = messageDigest.digest();
            return this;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public byte[] asBytes() {
        return data;
    }

    public String asString() {
        return new String(data, StandardCharsets.UTF_8);
    }

    public String asHex() {
        return asHexLower();
    }

    public String asHexUpper() {
        return new String(encodeHex(data, DIGITS_UPPER));
    }

    public String asHexLower() {
        return new String(encodeHex(data, DIGITS_LOWER));
    }

    public String asBase64() {
        return Base64.getEncoder().encodeToString(data);
    }

    public String asBase64UrlSafe() {
        return Base64.getUrlEncoder().encodeToString(data);
    }

    public static String aesIv() {
        return randomAscii(12);
    }

    public static String aesKey() {
        return randomAscii(16);
    }

    public static String[] rsaKeyBase64(int bits) {
        if (bits < 2048) {
            throw new IllegalArgumentException("RSA key size must be at least 2048 bits");
        }
        try {
            KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
            keyPairGenerator.initialize(bits, new SecureRandom());
            KeyPair keyPair = keyPairGenerator.generateKeyPair();
            RSAPublicKey publicKey = (RSAPublicKey) keyPair.getPublic();
            RSAPrivateKey privateKey = (RSAPrivateKey) keyPair.getPrivate();
            String[] keys = new String[] {
                Base64.getEncoder().encodeToString(publicKey.getEncoded()),
                Base64.getEncoder().encodeToString(privateKey.getEncoded())
            };
            return keys;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static String[] rsaKeyBase64() {
        return rsaKeyBase64(2048);
    }

    private static void validateAesParameters(byte[] key, byte[] iv) {
        if (key == null || !(key.length == 16 || key.length == 24 || key.length == 32)) {
            throw new IllegalArgumentException("AES key must be 16, 24, or 32 bytes");
        }
        if (iv == null || iv.length != 12) {
            throw new IllegalArgumentException("AES-GCM IV must be 12 bytes");
        }
    }

    private static String randomAscii(int length) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        SecureRandom random = new SecureRandom();
        StringBuilder value = new StringBuilder(length);
        for (int i = 0; i < length; i++) value.append(alphabet.charAt(random.nextInt(alphabet.length())));
        return value.toString();
    }
}

