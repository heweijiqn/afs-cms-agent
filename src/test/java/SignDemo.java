import lombok.extern.slf4j.Slf4j;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

@Slf4j
public class SignDemo {
    public static final String secure_key = "local-signing-example-key";

    public static void main(String[] args) {
        TreeMap<String, Object> request = new TreeMap<String, Object>();
        request.put("appId", "app_bc41a296ba");
        request.put("timestamp", 1715184000000l);
//        request.put("regionList", "CHN");
        request.put("dateStart", "2024-05-01");
        request.put("dateEnd", "2024-05-01");
        log.info("sign={}", getSign(request, secure_key));
    }

    /*
    param: secure_key: your secure_key
     */
    public static String getSign(Map<String, Object> request, String secure_key) {

        Set<Map.Entry<String, Object>> entries = request.entrySet();
        String str = "";
        int i = 0;
        for (Map.Entry<String, Object> e : entries) {
            i++;
            str += e.getKey();
            str += "=";
            str += e.getValue().toString();
            if (i != request.size()) {
                str += "&";
            }
        }
        str += "&secretKey=" + secure_key;
        return hmacSha256Hex(str, secure_key);

    }

    public static String hmacSha256Hex(String value, String key) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte item : digest) out.append(String.format("%02x", item & 0xff));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 failed", e);
        }
    }

}
