import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * 启动前数据库凭据校验工具：java -cp <mysql驱动jar> DbCheck.java <jdbcUrl> <username>
 * 密码从环境变量 DB_CHECK_PASSWORD 读取，避免出现在命令行/进程列表。
 * 退出码：0=连接成功；3=连接失败。
 */
public final class DbCheck {

    public static void main(String[] args) {
        if (args.length < 2) {
            System.err.println("DB_FAIL 参数不足：需要 jdbcUrl 与 username");
            System.exit(3);
        }
        String url = args[0];
        String user = args[1];
        String password = System.getenv("DB_CHECK_PASSWORD");
        if (password == null) {
            System.err.println("DB_FAIL 环境变量 DB_CHECK_PASSWORD 未设置");
            System.exit(3);
        }
        DriverManager.setLoginTimeout(5);
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT 1")) {
            if (!result.next()) {
                System.err.println("DB_FAIL 查询无结果");
                System.exit(3);
            }
            String version = connection.getMetaData().getDatabaseProductVersion();
            System.out.println("DB_OK MySQL " + version + " / " + connection.getCatalog());
        } catch (SQLException e) {
            System.err.println("DB_FAIL " + e.getErrorCode() + " " + e.getMessage());
            System.exit(3);
        }
    }
}