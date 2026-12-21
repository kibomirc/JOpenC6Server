package com.c6server.dao;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

public class DatabaseConnection {

    private static final String URL = "jdbc:sqlite:c6-server.db";

    /** Attesa massima (ms) quando un'altra connessione sta scrivendo, invece di SQLITE_BUSY subito. */
    private static final int BUSY_TIMEOUT_MS = 5000;

    private static Connection connection = null;


    private DatabaseConnection() {}

    /**
     * Connessione CONDIVISA usata da tutti i client C6 (ClientHandler la tiene
     * per tutta la sessione). NON va mai chiusa da chi la usa: niente
     * try-with-resources su questo metodo, altrimenti cadono tutti i client.
     * Per operazioni brevi e isolate (es. pagine web) usare {@link #openConnection()}.
     */
    public static synchronized Connection getConnection() throws SQLException {
        if (connection == null || connection.isClosed()) {
            try {
                connection = newConfiguredConnection();

                initTable(connection);

                System.out.println("Connessione a SQLite stabilita e Foreign Keys attivate.");

            } catch (SQLException e) {
                System.err.println("Impossibile connettersi al database: " + e.getMessage());
                throw e;
            }
        }
        return connection;
    }

    /**
     * Apre una connessione NUOVA e dedicata, che appartiene al chiamante e
     * va chiusa da lui, tipicamente con try-with-resources:
     * <pre>
     * try (Connection conn = DatabaseConnection.openConnection()) { ... }
     * </pre>
     * Chiuderla non tocca la connessione condivisa dei client C6, e le sue
     * transazioni (setAutoCommit/rollback) restano separate da quelle dei client.
     */
    public static Connection openConnection() throws SQLException {
        return newConfiguredConnection();
    }

    private static Connection newConfiguredConnection() throws SQLException {
        Connection conn = DriverManager.getConnection(URL);
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA foreign_keys = ON;");
            stmt.execute("PRAGMA busy_timeout = " + BUSY_TIMEOUT_MS + ";");
        } catch (SQLException e) {
            conn.close();
            throw e;
        }
        return conn;
    }

    private static void initTable(Connection conn) {

        String[] fileSql = {
                "users.sql",
                "rooms.sql",
                "rooms_member.sql",
                "user_preferences.sql",
                "netfriends.sql"
        };

        for (String nomeFile : fileSql) {
            try (InputStream is = DatabaseConnection.class.getClassLoader().getResourceAsStream(nomeFile)) {
                if (is == null) {
                    System.err.println("ATTENZIONE: File " + nomeFile + " non trovato in src/main/resources!");
                    continue;
                }

                String sqlScript = new String(is.readAllBytes(), StandardCharsets.UTF_8);

                try (Statement stmt = conn.createStatement()) {
                    stmt.executeUpdate(sqlScript);
                    System.out.println("Eseguito con successo lo script: " + nomeFile);
                }
            } catch (Exception e) {
                System.err.println("Errore durante l'esecuzione dello script " + nomeFile + ": " + e.getMessage());
            }
        }
    }


    public static void closeConnection() {
        if (connection != null) {
            try {
                if (!connection.isClosed()) {
                    connection.close();
                    System.out.println("Connessione a SQLite chiusa correttamente.");
                }
            } catch (SQLException e) {
                System.err.println("Errore durante la chiusura della connessione: " + e.getMessage());
            }
        }
    }
}