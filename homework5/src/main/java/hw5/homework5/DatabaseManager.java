package hw5.homework5;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

public class DatabaseManager {

    private Connection connection;

    public DatabaseManager(String parquetPath)
            throws SQLException {

        this.connection =
            DriverManager.getConnection("jdbc:duckdb:");

        Statement stmt = connection.createStatement();

        stmt.execute("SET memory_limit = '8GB'");
        stmt.execute("SET threads = 4");
        stmt.execute("SET temp_directory = './tmp'");

        stmt.execute(
            "CREATE VIEW dataset AS " +
            "SELECT * FROM read_parquet('" +
            parquetPath.replace("'", "''") +
            "')"
        );
    }

    public Connection getConnection() {
        return connection;
    }

    public void close() throws SQLException {
        connection.close();
    }

}
