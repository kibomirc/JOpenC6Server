package com.c6server.utils;

import com.c6server.ClientRegistry;
import com.c6server.c6enum.C6EnumRoom;
import com.c6server.c6enum.C6EnumRoomPreferences;
import com.c6server.dao.RoomDAO;
import com.c6server.model.RoomProfileEntity;
import com.c6server.packet.NotifyExitRoomPacket;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.List;

public class RoomsUtils {

    public static String getRoomNameProfile(byte[] decoded) {
        int lengthIndex = 12;
        int nameLength = decoded[lengthIndex] & 0xFF;
        return new String(decoded, lengthIndex + 1, nameLength, StandardCharsets.ISO_8859_1);
    }

    public static String getRoomName(byte[] decoded) {
            int nickLengthIndex = 12;
            int nickLength = decoded[nickLengthIndex] & 0xFF;

            int roomLengthIndex = nickLengthIndex + 1 + nickLength;   // salta il nickname
            int roomLength = decoded[roomLengthIndex] & 0xFF;

            return new String(decoded, roomLengthIndex + 1, roomLength, StandardCharsets.ISO_8859_1);
    }

    public static String getRoomMessage(byte[] decoded) {
        // salta il nickname
        int nickLengthIndex = 12;
        int nickLength = decoded[nickLengthIndex] & 0xFF;

        // salta il nome della stanza
        int roomLengthIndex = nickLengthIndex + 1 + nickLength;
        int roomLength = decoded[roomLengthIndex] & 0xFF;

        // blocco messaggio: [2 byte lunghezza][2 byte header][testo]
        int msgBlockIndex = roomLengthIndex + 1 + roomLength;
        int msgBlockLength = ((decoded[msgBlockIndex] & 0xFF) << 8)
                |  (decoded[msgBlockIndex + 1] & 0xFF);

        int textIndex  = msgBlockIndex + 4;       // salta lunghezza (2) + header (2)
        int textLength = msgBlockLength - 2;      // il blocco include i 2 byte di header

        return new String(decoded, textIndex, textLength, StandardCharsets.ISO_8859_1);
    }

    public static String getRoomDescription(byte[] decoded) {
        int nickLengthIndex = 12;
        int nickLength = decoded[nickLengthIndex] & 0xFF;

        int roomLengthIndex = nickLengthIndex + 1 + nickLength;
        int roomLength = decoded[roomLengthIndex] & 0xFF;

        int descLengthIndex = roomLengthIndex + 1 + roomLength;
        int descLength = decoded[descLengthIndex] & 0xFF;

        return new String(decoded, descLengthIndex + 1, descLength, StandardCharsets.ISO_8859_1);
    }

    public static RoomProfileEntity getRoomProfile(byte[] decoded) {
        RoomProfileEntity profile = new RoomProfileEntity();

        int offset = 12; // inizio nickname

        int nickLen = decoded[offset] & 0xFF;
        offset += 1 + nickLen;

        int roomLen = decoded[offset] & 0xFF;
        offset += 1 + roomLen;

        int descLen = decoded[offset] & 0xFF;
        offset += 1 + descLen;

        offset += 2; // tipo stanza + byte successivo

        int count = decoded[offset] & 0xFF;
        offset += 1;

        for (int i = 0; i < count; i++) {
            byte index = decoded[offset];
            byte val = decoded[offset + 1];
            try {
                C6EnumRoomPreferences pref = C6EnumRoomPreferences.fromBytes(index, val);
                profile.addGeneric(pref);
            } catch (IllegalArgumentException e) {
                System.out.println("Coppia non riconosciuta: " + index + "," + val);
            }
            offset += 2;
        }

        return profile;
    }

    public static String getTypeRoom(byte[] decoded) {
        int offset = 12; // inizio nickname

        int nickLen = decoded[offset] & 0xFF;
        offset += 1 + nickLen;

        int roomLen = decoded[offset] & 0xFF;
        offset += 1 + roomLen;

        int descLen = decoded[offset] & 0xFF;
        offset += 1 + descLen;

        byte typeCode = decoded[offset];

        return C6EnumRoom.fromCode(typeCode).name();
    }

    // Toglie l'utente dalla stanza e avvisa gli altri membri. Usato sia dall'uscita
// volontaria (EXIT_ROOM) sia dalla pulizia a fine sessione.
    public static void leaveRoom(String roomName, String nickname, RoomDAO roomDAO)
            throws IOException, SQLException, NoSuchAlgorithmException {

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

}
