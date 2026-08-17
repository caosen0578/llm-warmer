import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** 本地建表：把 db/schema.sql 的 CREATE TABLE 语句在本地测试库执行一遍（IF NOT EXISTS，幂等）。 */
public class DbInit {
    public static void main(String[] a) throws Exception {
        String url = "jdbc:mysql://47.119.189.29:65522/cbdb?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true";
        String sql = Files.readString(Paths.get("src/main/resources/db/schema.sql"));
        // 去掉整行注释，按分号切分
        StringBuilder sb = new StringBuilder();
        for (String line : sql.split("\r?\n")) {
            String t = line.trim();
            if (t.startsWith("--") || t.isEmpty()) continue;
            sb.append(line).append('\n');
        }
        List<String> stmts = new ArrayList<>();
        for (String s : sb.toString().split(";")) {
            if (s.trim().length() > 0) stmts.add(s.trim());
        }
        try (Connection c = DriverManager.getConnection(url, "root", "no1knowS");
             Statement st = c.createStatement()) {
            // 清理上一版无前缀的旧表（共享库不留残余）
            for (String old : new String[]{"model_endpoint", "warm_task", "task_execution"}) {
                st.execute("DROP TABLE IF EXISTS " + old);
                System.out.println("DROP old: " + old);
            }
            for (String s : stmts) {
                st.execute(s);
                String name = s.replaceAll("(?s).*TABLE IF NOT EXISTS\\s+(\\w+).*", "$1");
                System.out.println("OK: " + name);
            }
            System.out.println("---- 现有表 ----");
            ResultSet rs = st.executeQuery("SHOW TABLES LIKE '%warm%'");
            while (rs.next()) System.out.println("  " + rs.getString(1));
            ResultSet rs2 = st.executeQuery("SHOW TABLES LIKE 'model_endpoint'");
            while (rs2.next()) System.out.println("  " + rs2.getString(1));
            ResultSet rs3 = st.executeQuery("SHOW TABLES LIKE 'task_execution'");
            while (rs3.next()) System.out.println("  " + rs3.getString(1));
        }
        System.out.println("建表完成");
    }
}
