package com.c6server.handler;

import com.c6server.ClientRegistry;
import com.c6server.c6enum.C6EnumClient;
import com.c6server.c6enum.C6EnumRoom;
import com.c6server.c6enum.C6EnumUserProfilePreferences;
import com.c6server.dao.NetFriendsDAO;
import com.c6server.dao.RoomDAO;
import com.c6server.dao.UserDAO;
import com.c6server.dao.UserPreferencesDAO;
import com.c6server.model.*;
import com.c6server.packet.*;
import com.c6server.utils.*;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class ClientHandler {

    private static final Logger logger = LogManager.getLogger(ClientHandler.class);

    // -------------------------------------------------------------------------
    // Entry point — chiamato dal threadPool in C6ServerMain
    // -------------------------------------------------------------------------

    public static void handle(Socket socket, Connection conn) throws SQLException, IOException {
        String nickname = null;
        System.out.println("Nuova connessione da: " + socket.getInetAddress() + ":" + socket.getPort());

        try (Socket s = socket;
             InputStream in = s.getInputStream();
             OutputStream out = s.getOutputStream()) {

            byte[] key = sendHelo(out);

            byte[] buffer = new byte[1024];
            int bytesRead;
            while ((bytesRead = in.read(buffer)) != -1) {
                byte[] data      = Arrays.copyOf(buffer, bytesRead);
                byte[] orderKey  = ProtocolUtils.reorderKey(key);
                byte[] decoded   = ProtocolUtils.decodePacket(data, orderKey);
                byte   cmdClient = ProtocolUtils.extractCmdClient(decoded);

                if (cmdClient == C6EnumClient.LOGIN.getCode()) {
                    nickname = handleLogin(decoded, key, out, conn);

                    if (nickname == null) {
                        Thread.sleep(500);
                        break;
                    }

                    ClientRegistry.register(nickname, socket);
                    PingManagerUtils.getInstance().onClientConnected(nickname);

                    handleNewUsers(nickname, conn);
                }
                if (cmdClient == C6EnumClient.REQ_PULS.getCode()) {
                    handleReqPuls(decoded, out);
                }
                if (cmdClient == C6EnumClient.REQ_USERS.getCode()) {
                    handleReqUsers(decoded, out, nickname, conn);
                }
                if (cmdClient == C6EnumClient.OL_MESSAGE.getCode()) {
                    handleOLMessage(decoded,nickname);
                }
                if (cmdClient == C6EnumClient.DEL_USERS.getCode()) {
                    handleDelUsers(decoded, out, nickname, conn);
                }
                if (cmdClient == C6EnumClient.CLIENT_REQ_EXIT.getCode()) {
                    handleExitUser(nickname, conn);
                }
                if (cmdClient == C6EnumClient.PONG.getCode()) {
                    PingManagerUtils.getInstance().onPongReceived(nickname);
                }
                if (cmdClient == C6EnumClient.CHNG_STATUS.getCode()) {
                    handleChangeStatus(decoded, out, nickname,conn);
                }
                if (cmdClient == C6EnumClient.REQ_ROOM_LIST.getCode()) {
                    handleReqRoomList(nickname,conn,out);
                }
                if (cmdClient == C6EnumClient.ENTER_ROOM.getCode()) {
                    handleEnterRoom(decoded, nickname, conn, out);
                }
                if (cmdClient == C6EnumClient.MESSAGE_ROOM.getCode()) {
                    handleMessageRoom(decoded,nickname, conn, out);
                }
                if (cmdClient == C6EnumClient.EXIT_ROOM.getCode()) {
                    handleExitRoom(decoded,nickname, conn, out);
                }
                if (cmdClient == C6EnumClient.PROFILE_ROOM.getCode()) {
                    handleProfileRoom(decoded, out, nickname, conn);
                }
                if (cmdClient == C6EnumClient.PROFILE_USER.getCode()) {
                    handleProfileUser(decoded, out, nickname, conn);
                }
                if (cmdClient == C6EnumClient.CREATE_ROOM.getCode()) {
                    handleCreateRoom(decoded, out, nickname, conn);
                }
                if (cmdClient == C6EnumClient.REQ_SEARCH_NETFRIEND.getCode()) {
                    handleReqSearchNetFriend(decoded, out, nickname, conn);
                }
                if (cmdClient == C6EnumClient.REQ_SEARCH_NETFRIEND_EMAIL.getCode()) {
                    handleReqSearchNetFriendEmail(decoded, out, nickname, conn);
                }
                if (cmdClient == C6EnumClient.CLIENT_REQ_EXIT.getCode()) {
                    handleLogoutUser(out, nickname, conn);
                }
            }

        } catch (IOException | SQLException e) {
            logger.error("Errore connessione client " + nickname + " — " + e.getMessage());
        } catch (InterruptedException | NoSuchAlgorithmException e) {
        throw new RuntimeException(e);
        } finally {
            // qualunque sia il motivo (uscita pulita, errore, ping scaduto, eccezione imprevista)
            cleanupClient(nickname, conn);
        }
    }


    // -------------------------------------------------------------------------
    // Pulizia a fine sessione — eseguita sempre dal finally di handle()
    // -------------------------------------------------------------------------
    private static void cleanupClient(String nickname, Connection conn) {
        if (nickname == null) {
            return; // mai autenticato: non c'e' niente da pulire
        }

        // Prima fuori dal registro: un nuovo login e' possibile solo dopo online=0,
        // quindi non puo' togliere dal registro la nuova sessione dello stesso nick.
        ClientRegistry.unregister(nickname);
        try {
            PingManagerUtils.getInstance().onClientDisconnected(nickname);
        } catch (IOException e) {
            logger.error("Errore nel rimuovere il ping di " + nickname + " — " + e.getMessage());
        }

        try {
            // se e' gia' offline l'uscita volontaria (CLIENT_REQ_EXIT) ha gia' avvisato gli amici
            if (new UserDAO(conn).getStatusOnline(nickname)) {
                handleExitUser(nickname, conn); // online=0 + ExitUserPacket agli amici
            }
        } catch (IOException | SQLException | NoSuchAlgorithmException e) {
            logger.error("Errore nella pulizia di " + nickname + " — " + e.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // Handshake iniziale — invia HELO + key al client, restituisce la key
    // -------------------------------------------------------------------------

    private static byte[] sendHelo(OutputStream out)
            throws IOException, NoSuchAlgorithmException {

        byte[] heloProtocol = {0x20, 0x12, 0x00, 0x01, 0x00, 0x0B, 0x00, 0x02, 0x08};
        byte[] key = ProtocolUtils.codKey();

        byte[] heloMessage = new byte[heloProtocol.length + key.length];
        System.arraycopy(heloProtocol, 0, heloMessage, 0, heloProtocol.length);
        System.arraycopy(key, 0, heloMessage, heloProtocol.length, key.length);

        out.write(heloMessage);
        out.flush();
        return key;
    }

    // -------------------------------------------------------------------------
    // LOGIN — restituisce il nickname autenticato
    // -------------------------------------------------------------------------

    private static String handleLogin(byte[] decoded, byte[] key, OutputStream out, Connection conn)
            throws IOException, SQLException, NoSuchAlgorithmException {

        logger.info("Il client sta effettuando il login");

        LoginEntity loginEntity = ProtocolUtils.loginData(decoded);

        boolean nickCheck = ProtocolUtils.checkC6Control(key, loginEntity.getNick(), loginEntity.getNickEncoded(), false);

        if (!nickCheck) {
            logger.warn("Spoofing rilevato, connessione chiusa.");
            throw new IOException("Spoofing rilevato");
        }

        // Check se il nick esiste
        UserDAO userDAO = new UserDAO(conn);

        if (!userDAO.exists(loginEntity.getNick())) {
            LoginNoUserPacket loginNoUserPacket = new LoginNoUserPacket();
            loginNoUserPacket.setCount(0);

            out.write(loginNoUserPacket.getLoginNoUserPacket());
            out.flush();

            logger.warn("L'Utente non esiste: " + loginEntity.getNick());
            return null;
        }

        // check utente già connesso
        if(userDAO.getStatusOnline(loginEntity.getNick())) {
            LoginUserConnPacket loginUserConnPacket = new LoginUserConnPacket();
            loginUserConnPacket.setCount(0);

            out.write(loginUserConnPacket.getLoginUserConnPacket());
            out.flush();

            logger.warn("Utente già connesso! : " + loginEntity.getNick());
            return null;

        }
        // Devo per forza salvare in chiaro la password su db perchè la key cambia e quindi anche la codifica
        boolean passCheck = ProtocolUtils.checkC6Control(key, AESUtils.decrypt(userDAO.getPassword(loginEntity.getNick())), loginEntity.getPassEncoded(), true);
        if (!passCheck) {
            LoginErrorPassPacket loginErrorPassPacket = new LoginErrorPassPacket();
            loginErrorPassPacket.setCount(0);

            out.write(loginErrorPassPacket.getLoginErrorPassPacket());
            out.flush();

            logger.warn("Password sbagliata per: " + loginEntity.getNick());
            return null;
        }


        logger.info("Login riuscito per: " + loginEntity.getNick());

        out.write(buildInfoLoginResponse());
        out.flush();

        return loginEntity.getNick();
    }

    private static byte[] buildInfoLoginResponse() throws IOException {
        InfoLoginPacket infoLoginEntity = new InfoLoginPacket();
        infoLoginEntity.setCount(2);
        infoLoginEntity.setGif("http://localhost:80/images/banner1.gif");
        infoLoginEntity.setLinkBanner("http://localhost:80/welcome");
        infoLoginEntity.setNome("Banner 123");
        infoLoginEntity.setId("1");
        infoLoginEntity.setLinkButton("https://www.c6online.it");
        infoLoginEntity.setDescr("JC6Server");

        WelcomeEntityPacket welcomeEntityPacket = new WelcomeEntityPacket();
        welcomeEntityPacket.setCount(3);
        welcomeEntityPacket.setBenvenuto("Benvenuto. In italia sono ... non importa, goditi il momento!");

        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        buf.write(infoLoginEntity.getInfoLogin());
        buf.write(welcomeEntityPacket.getWelcomeMessage());
        return buf.toByteArray();
    }

    // -------------------------------------------------------------------------
    // REQ_PULS — invia i pulsanti; gestisce anche il caso wine (REQ_USERS accoppiato)
    // -------------------------------------------------------------------------

    private static void handleReqPuls(byte[] decoded, OutputStream out)
            throws IOException, NoSuchAlgorithmException {

        SendPulsPacket sendPulsPacket = new SendPulsPacket();
        sendPulsPacket.setCount(4);
        sendPulsPacket.setNumPuls(5);
        sendPulsPacket.addButton("JOpenC6 Server", "https://www.jopenc6.it");
        sendPulsPacket.addButton("OpenC6",  "https://web.archive.org/web/20040722065013/http://openc6.extracon.it/index.php");
        sendPulsPacket.addButton("Icona",   "https://www.icona.it/");
        sendPulsPacket.addButton("Alice",   "https://www.tim.it/");
        sendPulsPacket.addButton("Virgilio","https://www.virgilio.it/");

        out.write(sendPulsPacket.getSndPuls());
        out.flush();
        logger.debug("SND_PULS inviato");

        // quando sto in debug la REQ_USERS viene inviata insieme alla REQ_PULS
        if (C6EnumClient.REQ_USERS.getCode() == ProtocolUtils.extractCmdReqUserOnLogin(decoded)) {
            logger.debug("REQ_USERS accoppiato a REQ_PULS (casistica debug)");
            List<String> netFriends = ProtocolUtils.getReqUsersOnLogin(decoded);
            // TODO: sostituire con check reale su DB
            List<String> netFriendsOnline = List.of("nick"); // lista mockkata
            sendOnlineUsers(netFriendsOnline, 5, out);
        }
    }

    // -------------------------------------------------------------------------
    // REQ_USERS — salva la lista amici e risponde con gli utenti online
    // -------------------------------------------------------------------------

    private static void handleReqUsers(byte[] decoded, OutputStream out, String nickname, Connection conn)
            throws IOException, SQLException, NoSuchAlgorithmException {

        List<String> netFriends = ProtocolUtils.getReqUsers(decoded);
        logger.debug("REQ_USERS ricevuto, netFriends: " + netFriends);

        NetFriendsDAO netFriendsDAO = new NetFriendsDAO(conn);
        netFriendsDAO.addNetFriends(nickname,netFriends);

        List<String> netFriendsOnline = netFriendsDAO.getNetFriendsOnline(nickname);
        sendOnlineUsers(netFriendsOnline, 0, out);
    }


    //--------------------------------------------------------------------------
    // OL_MESSAGE - invia messaggio privato utente
    //--------------------------------------------------------------------------

    private static void handleOLMessage(byte[] decoded, String nickname) throws IOException {

        // senza login non si possono mandare messaggi
        if (nickname == null) {
            logger.error("OL_MESSAGE ignorato: client non autenticato");
            return;
        }

        MessageRequest messageRequest = ProtocolUtils.parseMessage(decoded);

        // anti-spoof
        if (!nickname.equals(messageRequest.getNickMittente())) {
            logger.error("OL_MESSAGE da " + nickname + " con mittente falso nel pacchetto: "
                    + messageRequest.getNickMittente());
            throw new IOException("Spoofing del mittente da parte di " + nickname);
        }

        SrvMessagePacket srvMessagePacket = new SrvMessagePacket();

        srvMessagePacket.setCount(6);
        srvMessagePacket.setNickMittente(nickname);
        srvMessagePacket.setNickDestinatario(messageRequest.getNickDestinatario());
        srvMessagePacket.setStile(messageRequest.getStile());
        srvMessagePacket.setMessaggio(messageRequest.getMessaggio());

        ClientRegistry.trySendTo(messageRequest.getNickDestinatario(), srvMessagePacket.getSrvMessagePacket());
    }

    // ------------------------------------------------------------------------
    // CHNG_STATUS - gestione cambio stato user
    // ------------------------------------------------------------------------
    private static void handleChangeStatus(byte[] decoded, OutputStream out, String nickname, Connection conn) {
         UserDAO userDAO = new UserDAO(conn);

        try {
            userDAO.updateStatus(nickname,UsersUtils.parseStatus(decoded));
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    // ------------------------------------------------------------------------
    // DEL_USERS - cancella un netfriend
    // ------------------------------------------------------------------------
    private static void handleDelUsers(byte[] decoded, OutputStream out, String nickname, Connection conn)
            throws IOException, SQLException, NoSuchAlgorithmException {

        List<String> netFriends = ProtocolUtils.getReqUsers(decoded);
        logger.debug("REQ_DEL ricevuto, netFriends: " + netFriends);

        NetFriendsDAO netFriendsDAO = new NetFriendsDAO(conn);
        netFriendsDAO.deleteNetFriends(nickname,netFriends);
    }

    // ------------------------------------------------------------------------
    // NEW_USERS - cancella un netfriend
    // ------------------------------------------------------------------------
    private static void handleNewUsers(String nickname, Connection conn)
            throws IOException, SQLException, NoSuchAlgorithmException {

        // prelevo tutti i netFriend che hanno "nickname" come amico
        NetFriendsDAO netFriendsDAO = new NetFriendsDAO(conn);
        netFriendsDAO.updateStatus(nickname,true);
        List<String> netFriendsToNotify = netFriendsDAO.getNetFriendsToNotify(nickname);

        NewUserPacket newUserPacket = new NewUserPacket();
        newUserPacket.setCount(0);
        newUserPacket.setNickname(nickname);

        // inviare il pacchetto NewUserPacket ai netFriend
        for(String netFriend : netFriendsToNotify) {
            ClientRegistry.trySendTo(netFriend, newUserPacket.getNewUserPacket());
        }
    }


    // ------------------------------------------------------------------------
    // EXIT_USERS - cancella un netfriend
    // ------------------------------------------------------------------------
    private static void handleExitUser(String nickname, Connection conn)
            throws IOException, SQLException, NoSuchAlgorithmException {

        // prelevo tutti i netFriend che hanno "nickname" come amico
        NetFriendsDAO netFriendsDAO = new NetFriendsDAO(conn);
        netFriendsDAO.updateStatus(nickname,false);
        List<String> netFriendsToNotify = netFriendsDAO.getNetFriendsToNotify(nickname);

        ExitUserPacket exitUserPacket = new ExitUserPacket();
        exitUserPacket.setCount(0);
        exitUserPacket.setNickname(nickname);

        // inviare il pacchetto NewUserPacket ai netFriend
        for(String netFriend : netFriendsToNotify) {
            ClientRegistry.trySendTo(netFriend, exitUserPacket.getExitUserPacket());
        }

        PingManagerUtils.getInstance().onClientDisconnected(nickname);
    }


    // ------------------------------------------------------------------------
    // REQ_ROOM_LIST - preleva dal db le room list da inviare al client
    // ------------------------------------------------------------------------
    private static void handleReqRoomList(String nickname, Connection conn, OutputStream out)
            throws IOException, SQLException, NoSuchAlgorithmException {

        System.out.println("L' Utente sta chiedendo le stanze");

        // TODO inviare le stanze create
        RoomDAO roomDAO = new RoomDAO(conn);
        List<String> roomList = roomDAO.getRoomsAndType();

        Map<String, List<String>> roomsByType = roomList.stream()
                .collect(Collectors.groupingBy(r -> r.split(",")[1],
                        Collectors.mapping(r -> r.split(",")[0], Collectors.toList())));

        List<String> publicServerRooms = roomsByType.getOrDefault(C6EnumRoom.PUBLIC_SERVER_ROOM.name(), List.of());
        List<String> publicUserRooms = roomsByType.getOrDefault(C6EnumRoom.PUBLIC_USER_ROOM.name(), List.of());

        SendRoomPacket sendRoomPacket = new SendRoomPacket();
        sendRoomPacket.setCount(0);

        for (String publicServerRoom : publicServerRooms) {
            sendRoomPacket.addRoom(publicServerRoom, roomDAO.getMembers(publicServerRoom).size());
        }

        for (String publicUserRoom : publicUserRooms) {
            sendRoomPacket.addNetFriendRoom(publicUserRoom, roomDAO.getMembers(publicUserRoom).size());
        }

        out.write(sendRoomPacket.getSendRoom());
        out.flush();

    }

    // ------------------------------------------------------------------------
    // ENTER_ROOM - preleva dal db le room list da inviare al client
    // ------------------------------------------------------------------------
    private static void handleEnterRoom(byte[] decoded ,String nickname, Connection conn, OutputStream out)
            throws IOException, SQLException, NoSuchAlgorithmException {

        System.out.println("L' Utente vuole entrare in una stanza");

        RoomDAO roomDAO = new RoomDAO(conn);
        String roomName = RoomsUtils.getRoomName(decoded);

        roomDAO.addMember(roomName,nickname);

        List<String> members = roomDAO.getMembers(roomName);

        EnterRoomPacket enterRoomPacket = new EnterRoomPacket();
        enterRoomPacket.setCount(0);
        enterRoomPacket.addRoom(roomName,members.size(),members);

        // notifica utente chat
        NotifyEnterRoomPacket notifyEnterRoomPacket = new NotifyEnterRoomPacket();
        notifyEnterRoomPacket.setRoom(roomName);
        notifyEnterRoomPacket.setCount(0);
        notifyEnterRoomPacket.setNickname(nickname);


        out.write(enterRoomPacket.getEnterRoomPacket());
        out.flush();

        for(String member : members) {
            if (!member.equals(nickname)) {
                ClientRegistry.trySendTo(member, notifyEnterRoomPacket.getNotifyRoomPacket());
            }
        }

    }


    // -------------------------------------------------------------------------
    // MESSAGE_ROOM — intercetta i messaggi inviati in room
    // -------------------------------------------------------------------------

    private static void handleMessageRoom(byte[] decoded,String nickname, Connection conn, OutputStream out)
            throws IOException, SQLException, NoSuchAlgorithmException {

        System.out.println("L utente " + nickname + " ha inviato un messaggio nella stanza!");

        RoomDAO roomDAO = new RoomDAO(conn);
        String roomName = RoomsUtils.getRoomName(decoded);

        MessageRoomPacket messageRoomPacket = new MessageRoomPacket();
        messageRoomPacket.setCount(0);
        messageRoomPacket.setNicknameMittente(nickname);
        messageRoomPacket.setRoomDestinazione(roomName);
        messageRoomPacket.setStile(new byte[]{ 0x00, 0x02 });
        messageRoomPacket.setMessaggio(RoomsUtils.getRoomMessage(decoded));

        List<String> members = roomDAO.getMembers(roomName);
        members.remove(nickname);

        for(String member : members) {
            if (!member.equals(nickname)) {
                ClientRegistry.trySendTo(member, messageRoomPacket.getMessageRoomPacket());
            }
        }
    }

    // ------------------------------------------------------------------------
    // EXIT_ROOM - Gestione
    // ------------------------------------------------------------------------
    private static void handleExitRoom(byte[] decoded,String nickname, Connection conn, OutputStream out)
            throws IOException, SQLException, NoSuchAlgorithmException {

        System.out.println("L' Utente è uscito dalla stanza");
        RoomDAO roomDAO = new RoomDAO(conn);

        String roomName = RoomsUtils.getRoomName(decoded);

        roomDAO.removeMember(roomName,nickname);

        NotifyExitRoomPacket notifyExitRoomPacket = new NotifyExitRoomPacket();
        notifyExitRoomPacket.setCount(0);
        notifyExitRoomPacket.setRoom(roomName);
        notifyExitRoomPacket.setNickname(nickname);

        List<String> members = roomDAO.getMembers(roomName);

        for(String member : members) {
            if (!member.equals(nickname)) {
                ClientRegistry.trySendTo(member, notifyExitRoomPacket.getNotifyRoomPacket());
            }
        }

        // se la room è privata ed ha tipo PUBLIC_USER_ROOM o PRIVATE_USER_ROOM
        // se si è ultimi ad uscire bisogna anche cancellare la stanza
        String typeRoom = roomDAO.getType(roomName);
        if(C6EnumRoom.PUBLIC_USER_ROOM.name().equals(typeRoom) || C6EnumRoom.PRIVATE_USER_ROOM.name().equals(typeRoom)) {
            if(roomDAO.getMembers(roomName).size() == 0) {
                roomDAO.delete(roomName);
            }
        }

    }


    // -------------------------------------------------------------------------
    // PROFILE_ROOM — invia i dati per la richiesta profilo della stanza
    // -------------------------------------------------------------------------

    private static void handleProfileRoom(byte[] decoded, OutputStream out, String nickname, Connection conn)
            throws IOException, SQLException, NoSuchAlgorithmException {

        System.out.println("Richiesta profilo stanza");

        // ESTRAZIONE NOME STANZA
        // devo estarre il nome della stanza dalla richieste
        String roomName = RoomsUtils.getRoomNameProfile(decoded);

        // controllare se la stanza esiste
         RoomDAO roomDAO = new RoomDAO(conn);


         if(roomDAO.exists(roomName)) {

             ProfileRoomPacket profileRoomPacket = new ProfileRoomPacket();
             profileRoomPacket.setCount(0);
             profileRoomPacket.setRoomType(roomDAO.getType(roomName));
             profileRoomPacket.setRoomName(roomName);
             profileRoomPacket.setDescrizioneRoom(roomDAO.getDescription(roomName));
             profileRoomPacket.setOwnerNickname(roomDAO.getOwnerNickname(roomName));

             if (roomDAO.getEta(roomName) != null) profileRoomPacket.addPreference(roomDAO.getEta(roomName));
             if (roomDAO.getGenere(roomName) != null) profileRoomPacket.addPreference(roomDAO.getGenere(roomName));
             if (roomDAO.getOrientamento(roomName) != null) profileRoomPacket.addPreference(roomDAO.getGenere(roomName));
             if (roomDAO.getOccupazione(roomName) != null) profileRoomPacket.addPreference(roomDAO.getOccupazione(roomName));
             if (roomDAO.getSport(roomName) != null) profileRoomPacket.addPreference(roomDAO.getSport(roomName));
             if (roomDAO.getAreaGeografica(roomName) != null) profileRoomPacket.addPreference(roomDAO.getAreaGeografica(roomName));
             if (roomDAO.getAreaGeografica(roomName) != null && roomDAO.getRegioneProvinciale(roomName) != null) profileRoomPacket.addPreference(roomDAO.getRegioneProvinciale(roomName));
             if (roomDAO.getHobby(roomName) != null) profileRoomPacket.addPreference(roomDAO.getHobby(roomName));
             if (roomDAO.getSport(roomName) != null) profileRoomPacket.addPreference(roomDAO.getSport(roomName));
             if (roomDAO.getGenereMusicale(roomName) != null) profileRoomPacket.addPreference(roomDAO.getGenereMusicale(roomName));
             if (roomDAO.getGenereCinematografico(roomName) != null) profileRoomPacket.addPreference(roomDAO.getGenereCinematografico(roomName));
             if (roomDAO.getComunitaVirtuale(roomName) != null) profileRoomPacket.addPreference(roomDAO.getComunitaVirtuale(roomName));
             if (roomDAO.getOdiCordiali(roomName) != null) profileRoomPacket.addPreference(roomDAO.getOdiCordiali(roomName));

             out.write(profileRoomPacket.getProfileRoomPacket());
             out.flush();
         }
    }

    // -------------------------------------------------------------------------
    // PROFILE_ROOM —  invia i dati per la richiesta profilo dell' utente
    // -------------------------------------------------------------------------

    private static void handleProfileUser(byte[] decoded, OutputStream out, String nickname, Connection conn)
            throws IOException, SQLException, NoSuchAlgorithmException {

        System.out.println("Richiesta profilo utente");
        String nickProfile = UsersUtils.getProfileName(decoded);

        UserDAO userDAO = new UserDAO(conn);

        if(userDAO.exists(nickProfile)) {
            UserPreferencesDAO userPreferencesDAO = new UserPreferencesDAO(conn);
            UserProfileEntity profilo = userPreferencesDAO.loadProfile(nickProfile);

            ProfileUserPacket profileUserPacket = new ProfileUserPacket();
            profileUserPacket.setNickname(nickProfile);
            profileUserPacket.setCount(0);
            profileUserPacket.setStatusNetFriend(userDAO.getStatusNetfriend(nickname));
            profileUserPacket.setEpochSeconds(563166600); // TODO aggiungere campo idleTime in tabella user in questo formato

            for (C6EnumUserProfilePreferences pref : profilo.toFlatList()) {
                profileUserPacket.addPreference(pref);
            }

            out.write(profileUserPacket.getProfileUserPacket());
            out.flush();
        } else {
            System.out.println("Nick non esistente!");
        }
    }

    // -------------------------------------------------------------------------
    // CREATE_ROOM — creazione room
    // -------------------------------------------------------------------------

    private static void handleCreateRoom(byte[] decoded, OutputStream out, String nickname, Connection conn)
            throws IOException, SQLException, NoSuchAlgorithmException {

        System.out.println("Richiesta creazione stanza");
        String roomName = RoomsUtils.getRoomName(decoded);
        String typeRoom = RoomsUtils.getTypeRoom(decoded);
        RoomProfileEntity roomProfile = RoomsUtils.getRoomProfile(decoded);

        RoomDAO roomDAO = new RoomDAO(conn);
        if(!roomDAO.exists(roomName)) {
            roomDAO.create(roomName,"descrizione",nickname,typeRoom,roomProfile);
        }

        handleEnterRoom(decoded ,nickname, conn, out);


    }

    // -------------------------------------------------------------------------
    // REQ_SEARCH_NETFRIEND — ricerca netFriends per profilo
    // -------------------------------------------------------------------------

    private static void handleReqSearchNetFriend(byte[] decoded, OutputStream out,String ownNick, Connection conn)
            throws IOException, SQLException, NoSuchAlgorithmException {
        // TODO nei data che avrò nel decode si dovrà vedere le preferenze di ricerca ed effettuare la ricerca dei netfriend idonei

        System.out.println("Richiesta netfriend profilo");


        /* Parametri mokkati saranno da prelevare da db e aggiungere la lista con i vari status
           attenzione va esternalizzato lo status: netFriendSearchPacket.addNetFriend("bigalex",C6EnumNetFriend.ONLY_NETFRIEND.getCode());
        */

        UserProfileSearchEntity search = NetFriendSearchUtils.parsePreferences(decoded);

        if (search.getEta() != null)                    System.out.println("ETA: "           + search.getEta());
        if (search.getGenere() != null)                 System.out.println("GENERE: "        + search.getGenere());
        if (search.getOrientamento() != null)           System.out.println("ORIENTAMENTO: "  + search.getOrientamento());
        if (search.getOccupazione() != null)            System.out.println("OCCUPAZIONE: "   + search.getOccupazione());
        if (search.getAreaGeografica() != null)         System.out.println("AREA GEO: "      + search.getAreaGeografica());
        if (search.getRegione() != null)                System.out.println("REGIONE: "       + search.getRegione());
        if (search.getHobby() != null)                  System.out.println("HOBBY: "         + search.getHobby());
        if (search.getSport() != null)                  System.out.println("SPORT: "         + search.getSport());
        if (search.getGenereMusicale() != null)         System.out.println("MUSICA: "        + search.getGenereMusicale());
        if (search.getGenereCinematografico() != null)  System.out.println("CINEMA: "        + search.getGenereCinematografico());
        if (search.getComunitaVirtuale() != null)       System.out.println("COMUNITA: "      + search.getComunitaVirtuale());
        if (search.getOdiCordiali() != null)            System.out.println("ODI: "           + search.getOdiCordiali());


        UserPreferencesDAO userPreferencesDAO = new UserPreferencesDAO(conn);
        UserDAO userDAO = new UserDAO(conn);

        List<String> nicknames = userPreferencesDAO.findUsersByPreferences(search, ownNick);

        NetFriendSearchPacket netFriendSearchPacket = new NetFriendSearchPacket();
        netFriendSearchPacket.setCount(0);
        for(String nickname: nicknames) {
            netFriendSearchPacket.addNetFriend(nickname, userDAO.getStatusNetfriend(nickname));
        }

        out.write(netFriendSearchPacket.getNetFriendSearchPacket());
        out.flush();

    }


    // -------------------------------------------------------------------------
    // REQ_SEARCH_NETFRIEND_EMAIL — ricerca netFriends per e-mail
    // -------------------------------------------------------------------------

    private static void handleReqSearchNetFriendEmail(byte[] decoded, OutputStream out, String ownNick, Connection conn)
            throws IOException, SQLException, NoSuchAlgorithmException {
        // TODO nei data che avrò nel decode si dovrà vedere le preferenze di ricerca ed effettuare la ricerca dei netfriend idonei

        System.out.println("Richiesta netfriend profilo");


        /* Parametri mokkati saranno da prelevare da db e aggiungere la lista con i vari status
           attenzione va esternalizzato lo status: netFriendSearchPacket.addNetFriend("bigalex",C6EnumNetFriend.ONLY_NETFRIEND.getCode());
        */

        String email = NetFriendSearchUtils.parseEmail(decoded);
        System.out.println("Ricerca per email: " + email);

        UserDAO userDAO = new UserDAO(conn);

        UserPreferencesDAO userPreferencesDAO = new UserPreferencesDAO(conn);
        String nickname = userPreferencesDAO.findByEmail(email);

        NetFriendSearchPacket netFriendSearchPacket = new NetFriendSearchPacket();
        netFriendSearchPacket.setCount(0);
        if(nickname != null) netFriendSearchPacket.addNetFriend(nickname,userDAO.getStatusNetfriend(nickname));


        out.write(netFriendSearchPacket.getNetFriendSearchPacket());
        out.flush();

    }

    // -------------------------------------------------------------------------
    // LOGOUT_USER — ricerca netFriends per profilo o e-mail
    // -------------------------------------------------------------------------

    private static void handleLogoutUser(OutputStream out, String nickname, Connection conn)
            throws IOException, SQLException, NoSuchAlgorithmException {

        System.out.println("Richiesta Logout Utente");

        LogoutUserPacket logoutUserPacket = new LogoutUserPacket();
        logoutUserPacket.setCount(0);
        logoutUserPacket.setNickname(nickname);

        out.write(logoutUserPacket.getLogoutUserPacket());
        out.flush();

    }

    // -------------------------------------------------------------------------
    // costruisce e invia SND_USERS
    // -------------------------------------------------------------------------

    public static void sendOnlineUsers(List<String> onlineNicks, int count, OutputStream out)
            throws IOException, NoSuchAlgorithmException {

        SendUsersPacket sendUsersPacket = new SendUsersPacket();
        sendUsersPacket.setCount(count);
        for (String nick : onlineNicks) {
            sendUsersPacket.addNetFriend(nick);
        }
        out.write(sendUsersPacket.getSndUsers());
        out.flush();
    }
}
