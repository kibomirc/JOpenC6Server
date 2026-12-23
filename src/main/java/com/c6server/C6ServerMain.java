package com.c6server;

import com.c6server.config.WebServer;
import com.c6server.dao.DatabaseConnection;
import com.c6server.dao.RoomDAO;
import com.c6server.dao.UserDAO;
import com.c6server.handler.ClientHandler;
import com.c6server.utils.HttpServerUtils;
import com.c6server.utils.PingManagerUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class C6ServerMain {

    private static final Logger logger = LogManager.getLogger(C6ServerMain.class);
    private static final int PORT = 4800;
    private static final ExecutorService threadPool = Executors.newCachedThreadPool();

    public static void main(String[] args) throws IOException, SQLException {

        // All'avvio nessuno puo' essere online: azzera i flag rimasti da un crash/stop precedente.
        // Crea anche la connessione condivisa (e le tabelle): non va chiusa, la usano i client.
        Connection conn = DatabaseConnection.getConnection();
        int resettati = new UserDAO(conn).resetAllOnline();
        logger.info("Reset online all'avvio: " + resettati + " utenti");

        int roomUserReset = new RoomDAO(conn).clearAllMembers();
        logger.info("Stanze svuotate all'avvio: " + roomUserReset + " membri rimossi");

        PingManagerUtils.getInstance().start();

        threadPool.submit(() -> {
            try {
                HttpServerUtils.startServer();
            } catch (Exception e) {
                logger.error("Errore HTTP server", e);
            }
        });

        threadPool.submit(() -> {
            try {
                WebServer.start();
            } catch (Exception e) {
                logger.error("Errore Tomcat", e);
            }
        });

        threadPool.submit(() -> {
            try (ServerSocket serverSocket = new ServerSocket(PORT)) {
                logger.info("In ascolto sulla porta " + PORT);
                while (true) {
                    Socket clientSocket = serverSocket.accept();
                    clientSocket.setKeepAlive(true);
                    threadPool.submit(() -> {
                        try {
                            Connection clientConn = DatabaseConnection.getConnection();
                            ClientHandler.handle(clientSocket, clientConn);
                        } catch (SQLException | IOException e) {
                            logger.error("Errore connessione!", e);
                        }
                    });
                }
            } catch (IOException e) {
                logger.error("Errore ServerSocket", e);
            }
        });
    }
}