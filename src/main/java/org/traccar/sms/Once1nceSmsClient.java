/*
 * Copyright 2024 - traccar.org
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.traccar.sms;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.traccar.config.Config;
import org.traccar.config.Keys;
import org.traccar.helper.DataConverter;
import org.traccar.notification.MessageException;

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

public class Once1nceSmsClient implements SmsManager {

    private static final String TOKEN_URL = "https://api.1nce.com/management-api/oauth/token";
    private static final String API_BASE = "https://api.1nce.com/management-api/v1";

    private final Client client;
    private final String username;
    private final String password;

    private String token;
    private Instant tokenExpiry;

    public static class TokenResponse {
        @JsonProperty("status_code")
        private int statusCode;
        @JsonProperty("access_token")
        private String accessToken;
        @JsonProperty("token_type")
        private String tokenType;
        @JsonProperty("expires_in")
        private int expiresIn;
        @JsonProperty("userId")
        private String userId;
        @JsonProperty("scope")
        private String scope;

        public String getAccessToken() {
            return accessToken;
        }

        public int getExpiresIn() {
            return expiresIn;
        }
    }

    public static class SmsPayload {
        @JsonProperty("payload")
        private String payload;
        @JsonProperty("dcs")
        private int dcs;
        @JsonProperty("source_address")
        private String sourceAddress = "Traccar";
        @JsonProperty("source_address_type")
        private SourceAddressType sourceAddressType = new SourceAddressType();
        @JsonProperty("expiry_date")
        private String expiryDate;

        public void setPayload(String payload) {
            this.payload = payload;
        }

        public void setDcs(int dcs) {
            this.dcs = dcs;
        }

        public void setExpiryDate(String expiryDate) {
            this.expiryDate = expiryDate;
        }
    }

    public static class SourceAddressType {
        @JsonProperty("id")
        private int id = 208; // Alphanumeric
    }

    public Once1nceSmsClient(Config config, Client client) {
        this.client = client;
        this.username = config.getString(Keys.SMS_1NCE_USERNAME);
        this.password = config.getString(Keys.SMS_1NCE_PASSWORD);
    }

    private synchronized void refreshToken() throws MessageException {
        if (token == null || Instant.now().isAfter(tokenExpiry)) {
            String credentials = username + ":" + password;
            String auth = "Basic " + DataConverter.printBase64(credentials.getBytes(StandardCharsets.UTF_8));

            Form form = new Form();
            form.param("grant_type", "client_credentials");

            try (Response response = client.target(TOKEN_URL)
                    .request()
                    .header("Authorization", auth)
                    .post(Entity.form(form))) {

                if (response.getStatus() / 100 == 2) {
                    TokenResponse tokenResponse = response.readEntity(TokenResponse.class);

                    // 1NCE uses the entire base64 access_token as-is, without decoding
                    token = tokenResponse.getAccessToken();
                    tokenExpiry = Instant.now().plus(tokenResponse.getExpiresIn() - 60, ChronoUnit.SECONDS);
                } else {
                    throw new MessageException("Failed to obtain 1NCE token: " + response.readEntity(String.class));
                }
            } catch (MessageException e) {
                throw e;
            } catch (Exception e) {
                throw new MessageException("Error parsing 1NCE token: " + e.getMessage());
            }
        }
    }

    @Override
    public void sendMessage(String iccid, String message, boolean command) throws MessageException {
        refreshToken();

        String url = API_BASE + "/sims/" + iccid + "/sms";

        SmsPayload payload = new SmsPayload();
        payload.setPayload(message);
        // Detect if hex (binary) or text
        payload.setDcs(message.matches("[0-9A-Fa-f]+") && message.length() % 2 == 0 ? 4 : 0);
        // Format expiry date as ISO-8601 without nanoseconds
        String expiryDate = DateTimeFormatter.ISO_INSTANT
                .format(Instant.now().plus(7, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS));
        payload.setExpiryDate(expiryDate);

        try (Response response = client.target(url)
                .request()
                .header("Authorization", "Bearer " + token)
                .post(Entity.entity(payload, MediaType.APPLICATION_JSON))) {

            if (response.getStatus() / 100 != 2) {
                throw new MessageException("Failed to send 1NCE SMS: " + response.readEntity(String.class));
            }
        }
    }
}
