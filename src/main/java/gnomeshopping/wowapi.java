package gnomeshopping;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;


public class wowapi {
    private static final ObjectMapper objectMapper = new ObjectMapper();
    private static final Duration CACHE_TTL = Duration.ofMinutes(5);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final int MAX_SEARCH_RESULTS = 25; //25 is max for Discord
    private static final Path CATALOG_DISK_PATH = Path.of("items.json");

    private static final HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(REQUEST_TIMEOUT)
            .build();

    private static final Properties prop;
    private static final ConcurrentHashMap<Integer, ItemOption> catalog = new ConcurrentHashMap<>();
    private static final Object CATALOG_WRITE_LOCK = new Object();

    static {
        try {
            prop = loadProperties();
            initCatalog();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static final String encodedAuth = buildEncodedAuth();

    private record CachedToken(String token, Instant expiresAt) {
        boolean isValid() {
            return token != null && !token.isBlank() && Instant.now().isBefore(expiresAt);
        }
    }

    private record CachedAuctionIndex(Map<Integer, AuctionData> byItemId, Instant fetchedAt) {
        boolean isFresh() {
            return byItemId != null && Duration.between(fetchedAt, Instant.now()).compareTo(CACHE_TTL) <= 0;
        }
    }

    public record itemData(String name, String icon, String quality, double vendor) {
    }

    public record ItemOption(int itemId, String name, String quality) {
    }

    public record Prices(Double allyPrice, int allyquant, Double nPrice, int nquant, boolean commodity, int itemID) {
    }

    private record AuctionData(long lowestPrice, int bestQuantity) {
    }

    private static volatile CachedToken cachedToken = new CachedToken(null, Instant.MIN);

    private static volatile CachedAuctionIndex commodityCache = new CachedAuctionIndex(null, Instant.MIN);
    private static volatile CachedAuctionIndex neutralCommodityCache = new CachedAuctionIndex(null, Instant.MIN);
    private static volatile CachedAuctionIndex auctionCache = new CachedAuctionIndex(null, Instant.MIN);
    private static volatile CachedAuctionIndex neutralAuctionCache = new CachedAuctionIndex(null, Instant.MIN);

    private static final ConcurrentHashMap<Integer, itemData> itemDataCache = new ConcurrentHashMap<>();


        private static Properties loadProperties () throws IOException {
            InputStream input = gnome.class.getClassLoader().getResourceAsStream("config.properties");
            return PropertiesController.readPropertiesFile(input);
        }

    private static List<ItemOption> loadLocalCatalog() throws IOException {
        if (!Files.isRegularFile(CATALOG_DISK_PATH) || Files.size(CATALOG_DISK_PATH) == 0) {
            return Collections.emptyList();
        }
        List<ItemOption> loaded = objectMapper.readValue(
                CATALOG_DISK_PATH.toFile(),
                new TypeReference<List<ItemOption>>() {}
        );
        return List.copyOf(loaded);
    }

    private static void initCatalog() throws IOException {
        for (ItemOption item : loadLocalCatalog()) {
            if (item != null && item.itemId() > 0 && item.name() != null && !item.name().isBlank()) {
                catalog.put(item.itemId(), item);
            }
        }
        // Merge any items previously discovered and persisted to disk
        if (Files.isRegularFile(CATALOG_DISK_PATH) && Files.size(CATALOG_DISK_PATH) > 0) {
            List<ItemOption> diskItems = objectMapper.readValue(
                    CATALOG_DISK_PATH.toFile(),
                    new TypeReference<List<ItemOption>>() {}
            );
            for (ItemOption item : diskItems) {
                if (item != null && item.itemId() > 0 && item.name() != null && !item.name().isBlank()) {
                    catalog.put(item.itemId(), item);
                }
            }
        }
    }

    private static void saveCatalogToDisk() throws IOException {
        synchronized (CATALOG_WRITE_LOCK) {
            List<ItemOption> snapshot = new ArrayList<>(catalog.values());
            snapshot.sort(Comparator
                    .comparing(ItemOption::name, String.CASE_INSENSITIVE_ORDER)
                    .thenComparingInt(ItemOption::itemId));

            if (CATALOG_DISK_PATH.getParent() != null) {
                Files.createDirectories(CATALOG_DISK_PATH.getParent());
            }
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(CATALOG_DISK_PATH.toFile(), snapshot);
        }
    }

    private static String buildEncodedAuth() {
        String clientId = prop != null ? prop.getProperty("bcid") : null;
        String clientSecret = prop != null ? prop.getProperty("btoken") : null;
        if (clientId == null || clientId.isBlank() || clientSecret == null || clientSecret.isBlank()) {
            throw new IllegalStateException("Missing bcid or btoken in config.properties");
        }
        String credentials = clientId.trim() + ":" + clientSecret.trim();
        return Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    }

        private static String getAccessToken () throws IOException, InterruptedException {
            CachedToken current = cachedToken;
            if (current.isValid()) {
                return current.token();
            }

            synchronized (wowapi.class) {
                current = cachedToken;
                if (current.isValid()) {
                    return current.token();
                }

                HttpRequest tokenRequest = HttpRequest.newBuilder()
                        .uri(URI.create("https://oauth.battle.net/token"))
                        .timeout(REQUEST_TIMEOUT)
                        .header("Authorization", "Basic " + encodedAuth)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials"))
                        .build();

                HttpResponse<String> tokenResponse = client.send(tokenRequest, HttpResponse.BodyHandlers.ofString());
                if (tokenResponse.statusCode() != 200) {
                    throw new IOException("Token request failed with HTTP " + tokenResponse.statusCode());
                }

                JsonNode root = objectMapper.readTree(tokenResponse.body());
                String token = root.path("access_token").asText("").trim();
                long expiresInSeconds = root.path("expires_in").asLong(0);
                long bufferSeconds = Math.min(60, expiresInSeconds / 10);
                Instant expiresAt = Instant.now().plusSeconds(Math.max(0, expiresInSeconds - bufferSeconds));

                CachedToken next = new CachedToken(token, expiresAt);
                cachedToken = next;
                return next.token();
            }
        }


        private String getWithNamespace (String url, String namespace) throws IOException, InterruptedException {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Battlenet-Namespace", namespace)
                    .header("Authorization", "Bearer " + getAccessToken())
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IOException("Blizz API error " + response.statusCode() + " for " + url);
            }
            return response.body();
        }

        private Map<Integer, AuctionData> getAuctionIndex (String url,boolean commodity, java.
        util.function.Supplier<CachedAuctionIndex> getter, java.util.function.Consumer<CachedAuctionIndex> setter)
            throws IOException, InterruptedException {
            CachedAuctionIndex current = getter.get();
            if (current.isFresh()) {
                return current.byItemId();
            }

            synchronized (getter) {
                current = getter.get();
                if (current.isFresh()) {
                    return current.byItemId();
                }
                String json = getWithNamespace(url, "dynamic-forever-us");
                Map<Integer, AuctionData> indexed = indexAuctions(json, commodity);
                setter.accept(new CachedAuctionIndex(indexed, Instant.now()));
                return indexed;
            }
        }

        private Map<Integer, AuctionData> indexAuctions (String myJson,boolean commodity) throws IOException {
            JsonNode rootNode = objectMapper.readTree(myJson);
            JsonNode auctions = rootNode.get("auctions");
            Map<Integer, AuctionData> map = new HashMap<>();
            if (auctions == null || !auctions.isArray()) {
                return map;
            }

            String priceField = commodity ? "unit_price" : "buyout";
            for (JsonNode auction : auctions) {
                JsonNode itemNode = auction.get("item");
                JsonNode priceNode = auction.get(priceField);
                JsonNode qtyNode = auction.get("quantity");
                if (itemNode == null || priceNode == null || qtyNode == null) {
                    continue;
                }

                int itemId = itemNode.path("id").asInt(-1);
                if (itemId == -1) {
                    continue;
                }

                long price = priceNode.asLong(Long.MAX_VALUE);
                int quantity = qtyNode.asInt(0);
                if (price == Long.MAX_VALUE || quantity <= 0) {
                    continue;
                }

                AuctionData existing = map.get(itemId);
                if (existing == null || price < existing.lowestPrice()) {
                    map.put(itemId, new AuctionData(price, quantity));
                } else if (price == existing.lowestPrice()) {
                    map.put(itemId, new AuctionData(existing.lowestPrice(), existing.bestQuantity() + quantity));
                }
            }
            return map;
        }

        private static AuctionData lookup (Map < Integer, AuctionData > index,int itemId){
            AuctionData data = index.get(itemId);
            return data != null ? data : new AuctionData(Long.MAX_VALUE, 0);
        }

        private static List<ItemOption> filterMatches(Collection<ItemOption> items, String needle) {
            return items.stream()
                    .filter(item -> item.name() != null && item.name().toLowerCase(Locale.ROOT).contains(needle))
                    .sorted(Comparator
                            .comparing((ItemOption item) -> !item.name().toLowerCase(Locale.ROOT).equals(needle))
                            .thenComparing(item -> !item.name().toLowerCase(Locale.ROOT).startsWith(needle))
                            .thenComparing(ItemOption::name, String.CASE_INSENSITIVE_ORDER))
                    .limit(MAX_SEARCH_RESULTS)
                    .collect(Collectors.toList());
        }

    public List<ItemOption> searchItems(String query) throws IOException, InterruptedException {
        if (query == null || query.isBlank()) {
            return Collections.emptyList();
        }
        String trimmed = query.trim();
        String needle = trimmed.toLowerCase(Locale.ROOT);

        List<ItemOption> localMatches = filterMatches(catalog.values(), needle);
        if (!localMatches.isEmpty()) {
            return localMatches;
        }

        String encodedName = URLEncoder.encode(trimmed, StandardCharsets.UTF_8);
        String body = getWithNamespace(
                "https://us.api.blizzard.com/data/wow/search/item?name.en_US=" + encodedName + "&locale=en_US",
                "static-forever-us"
        );

        JsonNode results = objectMapper.readTree(body).get("results");
        if (results == null || !results.isArray() || results.isEmpty()) {
            return Collections.emptyList();
        }

        boolean addedNew = false;
        List<ItemOption> apiMatches = new ArrayList<>();

        for (JsonNode entry : results) {
            JsonNode data = entry.get("data");
            if (data == null || !data.has("id")) {
                continue;
            }
            int id = data.path("id").asInt(-1);
            if (id <= 0) {
                continue;
            }

            JsonNode nameNode = data.get("name");
            String name = (nameNode != null && nameNode.isObject())
                    ? nameNode.path("en_US").asText("")
                    : (nameNode != null && nameNode.isTextual()) ? nameNode.asText("") : "";

            JsonNode qualNameNode = data.path("quality").path("name");
            String quality = qualNameNode.isObject()
                    ? qualNameNode.path("en_US").asText("")
                    : qualNameNode.isTextual() ? qualNameNode.asText("") : "";

            if (!name.isBlank()) {
                ItemOption option = new ItemOption(id, name, quality);
                if (catalog.putIfAbsent(id, option) == null) {
                    addedNew = true;
                }
                apiMatches.add(option);
            }
        }

        if (addedNew) {
            saveCatalogToDisk();
        }

        return filterMatches(apiMatches, needle);
    }

        public itemData getItemName ( int itemID) throws IOException, InterruptedException {
            itemData cached = itemDataCache.get(itemID);
            if (cached != null) {
                return cached;
            }

            String encodedId = URLEncoder.encode(String.valueOf(itemID), StandardCharsets.UTF_8);
            JsonNode itemNode = objectMapper.readTree(getWithNamespace(
                    "https://us.api.blizzard.com/data/wow/item/" + encodedId + "?locale=en_US",
                    "static-forever-us"
            ));
            String name = itemNode.path("name").asText("");
            String quality = itemNode.path("quality").path("name").asText("");
            double sellprice = itemNode.path("sell_price").asInt(0) / 10000.0;

            JsonNode mediaNode = objectMapper.readTree(getWithNamespace(
                    "https://us.api.blizzard.com/data/wow/media/item/" + encodedId + "?locale=en_US",
                    "static-forever-us"
            ));
            JsonNode assets = mediaNode.get("assets");
            String icon = (assets != null && assets.isArray() && !assets.isEmpty())
                    ? assets.get(0).path("value").asText("")
                    : "";

            itemData result = new itemData(name, icon, quality, sellprice);
            itemDataCache.put(itemID, result);
            return result;
        }


    public Prices getPriceByItemId(int itemID) throws IOException, InterruptedException {
        if (itemID <= 0) {
            return new Prices(-1.0, -1, -1.0, -1, true, itemID);
        }

        Map<Integer, AuctionData> commIndex = getAuctionIndex(
                "https://us.api.blizzard.com/data/wow/ruleset/2/auctions/111/commodities",
                true, () -> commodityCache, v -> commodityCache = v
        );
        AuctionData commodityAuctions = lookup(commIndex, itemID);

        if (commodityAuctions.lowestPrice() != Long.MAX_VALUE) {
            Map<Integer, AuctionData> neutralCommIndex = getAuctionIndex(
                    "https://us.api.blizzard.com/data/wow/ruleset/2/auctions/117/commodities",
                    true, () -> neutralCommodityCache, v -> neutralCommodityCache = v
            );
            AuctionData neutralCommodityAuctions = lookup(neutralCommIndex, itemID);
            return new Prices(
                    commodityAuctions.lowestPrice() / 10000.0,
                    commodityAuctions.bestQuantity(),
                    neutralCommodityAuctions.lowestPrice() / 10000.0,
                    neutralCommodityAuctions.bestQuantity(),
                    true,
                    itemID
            );
        }

        Map<Integer, AuctionData> aucIndex = getAuctionIndex(
                "https://us.api.blizzard.com/data/wow/ruleset/2/auctions/111",
                false, () -> auctionCache, v -> auctionCache = v
        );
        Map<Integer, AuctionData> neutralAucIndex = getAuctionIndex(
                "https://us.api.blizzard.com/data/wow/ruleset/2/auctions/117",
                false, () -> neutralAuctionCache, v -> neutralAuctionCache = v
        );

        AuctionData auctions = lookup(aucIndex, itemID);
        AuctionData neutralAuctions = lookup(neutralAucIndex, itemID);

        return new Prices(
                auctions.lowestPrice() / 10000.0,
                auctions.bestQuantity(),
                neutralAuctions.lowestPrice() / 10000.0,
                neutralAuctions.bestQuantity(),
                false,
                itemID
        );
    }

        public Prices getPrice(String name) throws IOException, InterruptedException {
            List<ItemOption> matches = searchItems(name);
            if (matches.isEmpty()) {
                return new Prices(-1.0, -1, -1.0, -1, true, -1);
            }
            return getPriceByItemId(matches.getFirst().itemId());
        }

    public wowapi() {
        }
    }
