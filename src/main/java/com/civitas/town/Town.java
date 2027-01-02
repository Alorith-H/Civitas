package com.civitas.town;

import com.civitas.city.District;
import com.civitas.city.DistrictManager;
import com.civitas.city.Era;
import com.civitas.city.EraManager;
import com.civitas.data.BuildingType;
import com.civitas.data.CivitasData;
import com.civitas.data.JobType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public final class Town {
    public UUID id;
    public String name;
    public UUID founder;
    public ResourceKey<Level> dimension;
    public BlockPos center;
    public int radius;
    public boolean autoApprove;
    /** Shared memory of groves and ore patches citizens have already walked to. */
    public final List<BlockPos> scoutMarks = new ArrayList<>();
    public long lastScoutNote;
    /** Next overview open starts on this tab; -1 means the default overview tab. Not saved. */
    public int guiTab = -1;
    transient int farmSearchCursor;
    public boolean findingFarmSite() { return !farmSearchHint.isEmpty(); }
    transient String farmSearchHint = "";
    public String plannerStatus = "尚未规划";
    public long lastPlanTick;
    public long lastMigrationTick;
    /** R100 last Minecraft day that admitted an immigrant; -1 if none. */
    public long lastImmigrationDay = -1L;
    /** R100 mayor toggle. Default on so older saves keep attracting citizens. */
    public boolean immigrationEnabled = true;
    /** R105 idle citizens gather at public places. Default on so older saves keep R104 behavior. */
    public boolean gatheringEnabled = true;
    /** R105 night gathering curfew. Default off so older saves keep R104 behavior. */
    public boolean curfewEnabled = false;
    /** R105 mayor relief grants. Default on so older saves keep R92 behavior. */
    public boolean reliefEnabled = true;
    /** R101 persisted social chronicle, oldest first, capped at {@link TownChronicle#CAP}. */
    public final List<TownChronicle.Entry> chronicle = new ArrayList<>();
    /** R101 stable event keys kept even after chronicle cap eviction. */
    public final LinkedHashSet<String> chronicleKeys = new LinkedHashSet<>();
    /** R102 persisted pairwise relationship scores, keyed by canonical UUID pair. */
    public final Map<String, CitizenRelations.Pair> relations = new LinkedHashMap<>();
    public long lastWageDay = -1;
    public long wagesPaid;
    /** Cumulative seller-side market tax collected by this town. */
    public long taxCollected;
    /** Cumulative wage expenditure from the town treasury. */
    public long wageExpense;
    /** Cumulative player donations of real banknotes into the abstract treasury. */
    public long donationIncome;
    /** True after the mayor has already received the current crisis warning. */
    public boolean fiscalCrisisWarned;
    /** Cumulative mayor-authorized relief paid from the town treasury. */
    public long reliefExpense;
    /** Cumulative mayor-authorized public procurement paid from the town treasury. */
    public long procurementExpense;
    /**
     * Remaining discretionary procurement allowance in yuan.
     * {@code -1} means uncapped so older saves keep R93 behavior.
     */
    public int procurementBudget = -1;
    /**
     * Remaining discretionary relief allowance in yuan.
     * {@code -1} means uncapped so older saves keep R92 behavior.
     */
    public int reliefBudget = -1;
    /**
     * Per-player civic reputation earned only from successful real banknote
     * donations. Missing saves load as empty; unknown players read as 0.
     */
    public final Map<UUID, Long> playerReputation = new LinkedHashMap<>();
    public long totalContribution;
    public int nextCitizenVariant;
    public final Map<UUID, Member> members = new LinkedHashMap<>();
    public final Map<UUID, CitizenRecord> citizens = new LinkedHashMap<>();
    public final Map<UUID, BuildingInstance> buildings = new LinkedHashMap<>();
    public final Map<UUID, Proposal> proposals = new LinkedHashMap<>();
    /** Production requests for specialists (smelter/miner/lumber) + courier delivery. */
    public final List<SupplyRequest> supplyRequests = new ArrayList<>();
    /** Legacy numeric stock from the first prototype; migrated into real barrels and erased. */
    public final Map<String, Integer> stock = new LinkedHashMap<>();
    public boolean stockMigrated;
    /** Mayor-adjustable inn nightly rate in yuan. */
    public int innNightlyRate;
    /**
     * Town treasury in yuan. Abstract ledger — never poured as physical note items.
     * Citizen savings and this field are the only money of record for the simulation.
     */
    public int treasuryYuan;
    /** -1 before the charter hall opens, then the amount actually issued (including zero). */
    public int foundingGrant = -1;
    /** Seller-side market tax in whole percent. Kept per town for mayor configuration. */
    public int marketTaxPercent = 5;
    public static final int MIN_MARKET_TAX_PERCENT = 0;
    public static final int MAX_MARKET_TAX_PERCENT = 25;
    /** Current city era (primitive → modern). Never force-replaces existing buildings. */
    public Era cityEra = Era.PRIMITIVE;
    /**
     * Colony style pack id (MineColonies-inspired), e.g. {@code medieval_oak}.
     * Chooses which blueprint visuals to use for each building kind.
     */
    public String colonyStyle = "";
    /** Persisted districts for city evolution policies. */
    public final List<District> districts = new ArrayList<>();
    /**
     * Recently settled player market request ids. Kept in the town save so a
     * replayed or duplicated request is rejected even after a restart.
     */
    public final LinkedHashSet<String> marketRequests = new LinkedHashSet<>();
    // The shared recent list also receives NPC requests. Never let its eviction
    // policy make a completed player wheat order executable again.
    final LinkedHashSet<String> mealReceipts = new LinkedHashSet<>();
    final LinkedHashSet<String> wheatReceipts = new LinkedHashSet<>();
    private static final int MAX_MARKET_REQUESTS = 256;
    /** Persistent real-goods/real-money online market delivery orders. */
    public final List<MarketOrder> marketOrders = new ArrayList<>();
    /**
     * Personal vault accounts, backed by real banknotes in the town's single
     * physical vault. These are deliberately separate from {@link #treasuryYuan}
     * and from the market's real cash float.
     */
    public final Map<UUID, Integer> vaultAccounts = new LinkedHashMap<>();
    /** Successful vault request ids survive reload so a replayed order cannot pay twice. */
    public final LinkedHashSet<String> vaultRequests = new LinkedHashSet<>();
    /** Committed vault transactions. An in-flight intent, when present, lives in vaultPending. */
    public final List<String> vaultJournal = new ArrayList<>();
    /**
     * R67 durable write-ahead record for the single vault transaction currently
     * being applied. It is copied into the town SavedData before any physical
     * note or account mutation and cleared only after the committed result is
     * persisted. Null/empty means there is no unresolved vault transaction.
     */
    public CompoundTag vaultPending;
    /**
     * R68 durable write-ahead record for one market transaction. The
     * exact market/player slot layouts and the quoted price are saved before
     * the first item or note moves, then cleared only after the commit marker
     * is durable. It is separate from the vault intent and market requests.
     */
    public CompoundTag marketPending;
    /** Block position of the real vault container once a mayor has opened one. */
    public boolean hasVaultPos;
    public int vaultX;
    public int vaultY;
    public int vaultZ;
    private static final int MAX_VAULT_REQUESTS = 256;
    private static final int MAX_VAULT_JOURNAL = 256;

    public Town(UUID id, String name, UUID founder, ResourceKey<Level> dimension, BlockPos center) {
        this.id = id;
        this.name = name;
        this.founder = founder;
        this.dimension = dimension;
        this.center = center;
        this.radius = CivitasData.rules().territoryRadius();
        this.innNightlyRate = CivitasData.rules().innNightlyRateDefault();
        this.cityEra = Era.PRIMITIVE;
        this.colonyStyle = CivitasData.defaultStyleId();
    }

    public long reputationOf(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        return Math.max(0L, playerReputation.getOrDefault(playerId, 0L));
    }

    public void addReputation(UUID playerId, long delta) {
        if (playerId == null || delta <= 0L) {
            return;
        }
        playerReputation.merge(playerId, delta, Long::sum);
    }

    public void creditTreasury(int yuan) {
        if (yuan > 0) {
            this.treasuryYuan = Math.max(0, this.treasuryYuan + yuan);
        }
    }

    public boolean debitTreasury(int yuan) {
        if (yuan <= 0) {
            return true;
        }
        if (this.treasuryYuan < yuan) {
            return false;
        }
        this.treasuryYuan -= yuan;
        return true;
    }

    public boolean hasMarketRequest(String requestId) {
        return requestId != null && (marketRequests.contains(requestId) || wheatReceipts.contains(requestId) || mealReceipts.contains(requestId));
    }

    public void rememberMarketRequest(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return;
        }
        marketRequests.add(requestId);
        while (marketRequests.size() > MAX_MARKET_REQUESTS) {
            marketRequests.remove(marketRequests.iterator().next());
        }
    }

    public int vaultBalance(UUID playerId) {
        Integer balance = vaultAccounts.get(playerId);
        return balance == null ? 0 : Math.max(0, balance);
    }

    public boolean creditVault(UUID playerId, int yuan) {
        if (playerId == null || yuan <= 0) {
            return false;
        }
        int balance = vaultBalance(playerId);
        if (balance > Integer.MAX_VALUE - yuan) {
            return false;
        }
        vaultAccounts.put(playerId, balance + yuan);
        return true;
    }

    public boolean debitVault(UUID playerId, int yuan) {
        if (playerId == null || yuan <= 0) {
            return false;
        }
        int balance = vaultBalance(playerId);
        if (balance < yuan) {
            return false;
        }
        if (balance == yuan) {
            vaultAccounts.remove(playerId);
        } else {
            vaultAccounts.put(playerId, balance - yuan);
        }
        return true;
    }

    public int totalVaultAccounts() {
        int total = 0;
        for (int balance : vaultAccounts.values()) {
            if (balance > 0 && total <= Integer.MAX_VALUE - balance) {
                total += balance;
            }
        }
        return total;
    }

    public boolean hasVaultRequest(String requestId) {
        return requestId != null && vaultRequests.contains(requestId);
    }

    public void rememberVaultRequest(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return;
        }
        vaultRequests.add(requestId);
        while (vaultRequests.size() > MAX_VAULT_REQUESTS) {
            vaultRequests.remove(vaultRequests.iterator().next());
        }
    }

    public void recordVaultJournal(String line) {
        if (line == null || line.isBlank()) {
            return;
        }
        vaultJournal.add(line);
        while (vaultJournal.size() > MAX_VAULT_JOURNAL) {
            vaultJournal.remove(0);
        }
    }

    public Optional<BlockPos> vaultPos() {
        return hasVaultPos ? Optional.of(new BlockPos(vaultX, vaultY, vaultZ)) : Optional.empty();
    }

    public void setVaultPos(BlockPos pos) {
        hasVaultPos = pos != null;
        vaultX = pos == null ? 0 : pos.getX();
        vaultY = pos == null ? 0 : pos.getY();
        vaultZ = pos == null ? 0 : pos.getZ();
    }

    public Optional<Member> member(UUID playerId) {
        return Optional.ofNullable(members.get(playerId));
    }

    public boolean isManager(UUID playerId) {
        return TownRoles.isManager(this, playerId);
    }

    public boolean isMember(UUID playerId) {
        return TownRoles.isMember(this, playerId);
    }

    public int citizenCount() {
        int count = 0;
        for (CitizenRecord record : citizens.values()) {
            if (record.alive) {
                count++;
            }
        }
        return count;
    }

    public Collection<CitizenRecord> aliveCitizens() {
        List<CitizenRecord> result = new ArrayList<>();
        for (CitizenRecord record : citizens.values()) {
            if (record.alive) {
                result.add(record);
            }
        }
        return result;
    }

    public int housingCapacity() {
        int capacity = 0;
        for (BuildingInstance building : buildings.values()) {
            BuildingType type = building.type();
            if (building.isOperational() && type != null) {
                capacity += type.effectiveHousing(building.level);
            }
        }
        return capacity;
    }

    public int bedsUsed() {
        int used = 0;
        for (CitizenRecord record : citizens.values()) {
            if (record.alive && record.homeId != null) {
                used++;
            }
        }
        for (Member member : members.values()) {
            if (member.homeId != null) {
                used++;
            }
        }
        return used;
    }

    public int freeBeds() {
        return Math.max(0, housingCapacity() - bedsUsed());
    }

    public Map<UUID, Integer> homeOccupancy() {
        Map<UUID, Integer> occupied = new LinkedHashMap<>();
        for (CitizenRecord record : citizens.values()) {
            if (record.alive && record.homeId != null) {
                occupied.merge(record.homeId, 1, Integer::sum);
            }
        }
        for (Member member : members.values()) {
            if (member.homeId != null) {
                occupied.merge(member.homeId, 1, Integer::sum);
            }
        }
        return occupied;
    }

    public int occupants(UUID buildingId) {
        return homeOccupancy().getOrDefault(buildingId, 0);
    }

    /** Owned / municipal homes only — not inns. */
    public UUID findFreeHouse() {
        return findFreeHouseFor(null);
    }

    public UUID findFreeHouseFor(CitizenRecord citizen) {
        Map<UUID, Integer> occupied = homeOccupancy();
        if (citizen != null && citizen.relatedTo != null) {
            CitizenRecord kin = citizens.get(citizen.relatedTo);
            if (kin != null && kin.alive && kin.homeId != null && kin.owns()) {
                BuildingInstance shared = buildings.get(kin.homeId);
                BuildingType type = shared == null ? null : shared.type();
                if (shared != null && shared.status == BuildingStatus.COMPLETE && type != null
                        && !type.lodging()
                        && occupied.getOrDefault(shared.id, 0) < type.effectiveHousing(shared.level)) {
                    return shared.id;
                }
            }
        }
        for (BuildingInstance building : buildings.values()) {
            BuildingType type = building.type();
            if (!building.isOperational() || type == null || type.lodging()) {
                continue;
            }
            if (type.effectiveHousing(building.level) <= 0) {
                continue;
            }
            if (occupied.getOrDefault(building.id, 0) < type.effectiveHousing(building.level)) {
                return building.id;
            }
        }
        return null;
    }

    public UUID findInnBed() {
        Map<UUID, Integer> occupied = homeOccupancy();
        for (BuildingInstance building : buildings.values()) {
            BuildingType type = building.type();
            if (!building.isOperational() || type == null || !type.lodging()) {
                continue;
            }
            if (occupied.getOrDefault(building.id, 0) < type.effectiveHousing(building.level)) {
                return building.id;
            }
        }
        return null;
    }

    public BuildingInstance inn() {
        return firstCompleted(ResourceLocation.fromNamespaceAndPath("civitas", "inn"));
    }

    public boolean isLodging(UUID buildingId) {
        BuildingInstance building = buildings.get(buildingId);
        BuildingType type = building == null ? null : building.type();
        return type != null && type.lodging();
    }

    public UUID findFreeHouseExcluding(UUID excluded) {
        Map<UUID, Integer> occupied = new LinkedHashMap<>();
        for (CitizenRecord record : citizens.values()) {
            if (record.alive && record.homeId != null && !record.homeId.equals(excluded)) {
                occupied.merge(record.homeId, 1, Integer::sum);
            }
        }
        for (Member member : members.values()) {
            if (member.homeId != null && !member.homeId.equals(excluded)) {
                occupied.merge(member.homeId, 1, Integer::sum);
            }
        }
        for (BuildingInstance building : buildings.values()) {
            if (building.id.equals(excluded)) {
                continue;
            }
            BuildingType type = building.type();
            if (building.isOperational() && type != null && !type.lodging()
                    && type.effectiveHousing(building.level) > 0) {
                if (occupied.getOrDefault(building.id, 0) < type.effectiveHousing(building.level)) {
                    return building.id;
                }
            }
        }
        return null;
    }

    public int jobSlots(ResourceLocation jobId) {
        int slots = 0;
        for (BuildingInstance building : buildings.values()) {
            BuildingType type = building.type();
            if (building.isOperational() && type != null) {
                slots += type.effectiveJobs(building.level).getOrDefault(jobId, 0);
            }
        }
        return slots;
    }

    public int jobSlots(String jobId) {
        ResourceLocation id = ResourceLocation.tryParse(jobId);
        return id == null ? 0 : jobSlots(id);
    }

    public int workers(String jobId) {
        if (jobId == null || jobId.isBlank()) {
            return 0;
        }
        int workers = 0;
        for (CitizenRecord record : citizens.values()) {
            if (record.alive && jobId.equals(record.jobId)) {
                workers++;
            }
        }
        for (Member member : members.values()) {
            if (jobId.equals(member.jobId)) {
                workers++;
            }
        }
        return workers;
    }

    public int npcWorkers(String jobId) {
        int workers = 0;
        for (CitizenRecord record : citizens.values()) {
            if (record.alive && jobId != null && jobId.equals(record.jobId)) {
                workers++;
            }
        }
        return workers;
    }

    public boolean hasFreeJobSlot(String jobId) {
        return jobSlots(jobId) > workers(jobId);
    }

    public List<BuildingInstance> completedOfType(ResourceLocation typeId) {
        List<BuildingInstance> result = new ArrayList<>();
        String kind = BuildingType.kindOf(typeId);
        for (BuildingInstance building : buildings.values()) {
            if (building.isOperational() && BuildingType.isKind(building.typeId, kind)) {
                result.add(building);
            }
        }
        result.sort(Comparator.comparingLong(b -> b.createdTick));
        return result;
    }

    public BuildingInstance firstCompletedKind(String kind) {
        for (BuildingInstance building : buildings.values()) {
            if (building.isOperational() && BuildingType.isKind(building.typeId, kind)) {
                return building;
            }
        }
        return null;
    }

    public List<BuildingInstance> completedWithJob(String jobId) {
        List<BuildingInstance> result = new ArrayList<>();
        for (BuildingInstance building : buildings.values()) {
            BuildingType type = building.type();
            if (building.isOperational() && type != null) {
                ResourceLocation job = ResourceLocation.tryParse(jobId);
                if (job != null && type.jobs().containsKey(job)) {
                    result.add(building);
                }
            }
        }
        result.sort(Comparator.comparingLong(b -> b.createdTick));
        return result;
    }

    public BuildingInstance firstCompleted(ResourceLocation typeId) {
        List<BuildingInstance> result = completedOfType(typeId);
        return result.isEmpty() ? null : result.get(0);
    }

    public BuildingInstance warehouse() {
        for (BuildingInstance building : buildings.values()) {
            BuildingType type = building.type();
            if (building.isOperational() && type != null && type.storage()) {
                return building;
            }
        }
        return null;
    }

    public BuildingInstance townHall() {
        return firstCompleted(ResourceLocation.fromNamespaceAndPath("civitas", "town_hall"));
    }

    public BuildingInstance market() {
        return firstCompleted(ResourceLocation.fromNamespaceAndPath("civitas", "market"));
    }

    public BuildingInstance mine() {
        return firstCompleted(ResourceLocation.fromNamespaceAndPath("civitas", "mine"));
    }

    public BuildingInstance lumberCamp() {
        return firstCompleted(ResourceLocation.fromNamespaceAndPath("civitas", "lumber_camp"));
    }

    public BuildingInstance findBuildingAt(BlockPos pos) {
        for (BuildingInstance building : buildings.values()) {
            if (building.isOperational() && building.anchorPos().equals(pos)) {
                return building;
            }
        }
        return null;
    }

    public BuildingInstance findBuilding(UUID id) {
        return buildings.get(id);
    }

    public int foodCount() {
        int count = 0;
        for (String food : CivitasData.rules().foods()) {
            count += stock.getOrDefault(food, 0);
        }
        return count;
    }

    public boolean consumeFood() {
        for (String food : CivitasData.rules().foods()) {
            int count = stock.getOrDefault(food, 0);
            if (count > 0) {
                if (count == 1) {
                    stock.remove(food);
                } else {
                    stock.put(food, count - 1);
                }
                return true;
            }
        }
        return false;
    }

    public int stockCount(String itemId) {
        return stock.getOrDefault(itemId, 0);
    }

    public void addStock(String itemId, int count) {
        if (count <= 0) {
            return;
        }
        stock.merge(itemId, count, Integer::sum);
    }

    public int removeStock(String itemId, int count) {
        int available = stock.getOrDefault(itemId, 0);
        int removed = Math.min(available, Math.max(0, count));
        if (removed <= 0) {
            return 0;
        }
        if (available == removed) {
            stock.remove(itemId);
        } else {
            stock.put(itemId, available - removed);
        }
        return removed;
    }

    public Map<String, Integer> missingMaterials(Map<String, Integer> materials) {
        Map<String, Integer> missing = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : materials.entrySet()) {
            int lacking = entry.getValue() - stock.getOrDefault(entry.getKey(), 0);
            if (lacking > 0) {
                missing.put(entry.getKey(), lacking);
            }
        }
        return missing;
    }

    public boolean canAfford(Map<String, Integer> materials) {
        return missingMaterials(materials).isEmpty();
    }

    public void consumeMaterials(Map<String, Integer> materials) {
        for (Map.Entry<String, Integer> entry : materials.entrySet()) {
            removeStock(entry.getKey(), entry.getValue());
        }
    }

    public List<Proposal> proposalList() {
        List<Proposal> list = new ArrayList<>(proposals.values());
        list.sort(Comparator.comparingLong(p -> p.createdTick));
        return list;
    }

    public List<BuildingInstance> buildingList() {
        List<BuildingInstance> list = new ArrayList<>(buildings.values());
        list.sort(Comparator.comparingLong(b -> b.createdTick));
        return list;
    }

    public List<CitizenRecord> citizenList() {
        List<CitizenRecord> list = new ArrayList<>(aliveCitizens());
        list.sort(Comparator.comparing(r -> r.name == null ? "" : r.name));
        return list;
    }

    /**
     * Deterministic fiscal health from real treasury, one cycle of active wage
     * obligations, and current arrears.
     */
    public String fiscalStatus(int activeDailyWageObligations) {
        int obligations = Math.max(0, activeDailyWageObligations);
        long arrears = totalWageArrears();
        if (arrears <= 0 && (obligations <= 0 || treasuryYuan >= obligations)) {
            return "健康";
        }
        if (treasuryYuan <= 0 && (obligations > 0 || arrears > 0)) {
            return "危机";
        }
        if (treasuryYuan > 0 && (arrears > 0 || treasuryYuan < obligations)) {
            return "预警";
        }
        return "健康";
    }

    /** Live total of persisted citizen wage arrears. Dead records are ignored. */
    public long totalWageArrears() {
        long total = 0L;
        for (CitizenRecord record : citizens.values()) {
            if (record != null && record.alive) {
                total += Math.max(0, record.wageArrears);
            }
        }
        return total;
    }

    public int stockTotal() {
        int total = 0;
        for (int value : stock.values()) {
            total += value;
        }
        return total;
    }

    public String buildingName(UUID buildingId) {
        if (buildingId == null) {
            return "无";
        }
        BuildingInstance building = buildings.get(buildingId);
        return building == null ? "无" : building.typeName();
    }

    public String jobDisplayName(String jobId) {
        if (jobId == null || jobId.isBlank()) {
            return "待业";
        }
        JobType job = CivitasData.jobOrNull(jobId);
        return job == null ? jobId : job.name();
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putUUID("id", id);
        tag.putString("name", name);
        tag.putUUID("founder", founder);
        tag.putString("dimension", dimension.location().toString());
        tag.putInt("centerX", center.getX());
        tag.putInt("centerY", center.getY());
        tag.putInt("centerZ", center.getZ());
        tag.putInt("radius", radius);
        tag.putBoolean("auto", autoApprove);
        tag.putString("planner", plannerStatus);
        tag.putLong("lastPlan", lastPlanTick);
        tag.putLong("lastMigration", lastMigrationTick);
        tag.putLong("lastImmigrationDay", lastImmigrationDay);
        tag.putBoolean("immigrationEnabled", immigrationEnabled);
        tag.putBoolean("gatheringEnabled", gatheringEnabled);
        tag.putBoolean("curfewEnabled", curfewEnabled);
        tag.putBoolean("reliefEnabled", reliefEnabled);
        tag.putLong("lastWageDay", lastWageDay);
        tag.putLong("wagesPaid", wagesPaid);
        tag.putLong("taxCollected", Math.max(0, taxCollected));
        tag.putLong("wageExpense", Math.max(0, wageExpense));
        tag.putLong("donationIncome", Math.max(0, donationIncome));
        tag.putBoolean("fiscalCrisisWarned", fiscalCrisisWarned);
        tag.putLong("reliefExpense", Math.max(0, reliefExpense));
        tag.putLong("procurementExpense", Math.max(0, procurementExpense));
        tag.putInt("procurementBudget", procurementBudget < 0 ? -1 : procurementBudget);
        tag.putInt("reliefBudget", reliefBudget < 0 ? -1 : reliefBudget);
        ListTag reputationList = new ListTag();
        playerReputation.forEach((playerId, value) -> {
            if (playerId == null || value == null || value <= 0L) {
                return;
            }
            CompoundTag one = new CompoundTag();
            one.putUUID("player", playerId);
            one.putLong("value", value);
            reputationList.add(one);
        });
        tag.put("playerReputation", reputationList);
        tag.putLong("totalContribution", totalContribution);
        tag.putInt("nextVariant", nextCitizenVariant);
        tag.putBoolean("stockMigrated", stockMigrated);
        tag.putInt("innNightlyRate", innNightlyRate);
        tag.putInt("treasuryYuan", Math.max(0, treasuryYuan));
        tag.putInt("foundingGrant", foundingGrant);
        tag.putInt("marketTaxPercent", Math.max(MIN_MARKET_TAX_PERCENT,
                Math.min(MAX_MARKET_TAX_PERCENT, marketTaxPercent)));
        tag.putString("colonyStyle", colonyStyle == null ? "" : colonyStyle);
        EraManager.saveTown(tag, this);
        DistrictManager.saveTown(tag, this);

        ListTag memberList = new ListTag();
        members.values().forEach(member -> memberList.add(member.save()));
        tag.put("members", memberList);

        ListTag citizenList = new ListTag();
        citizens.values().forEach(record -> citizenList.add(record.save()));
        tag.put("citizens", citizenList);

        ListTag buildingList = new ListTag();
        buildings.values().forEach(building -> buildingList.add(building.save()));
        tag.put("buildings", buildingList);

        ListTag proposalList = new ListTag();
        proposals.values().forEach(proposal -> proposalList.add(proposal.save()));
        tag.put("proposals", proposalList);

        ListTag supplyList = new ListTag();
        supplyRequests.forEach(req -> supplyList.add(req.save()));
        tag.put("supplyRequests", supplyList);

        CompoundTag stockTag = new CompoundTag();
        stock.forEach(stockTag::putInt);
        tag.put("stock", stockTag);
        ListTag scouts = new ListTag();
        for (BlockPos mark : scoutMarks) {
            CompoundTag one = new CompoundTag();
            one.putInt("x", mark.getX());
            one.putInt("y", mark.getY());
            one.putInt("z", mark.getZ());
            scouts.add(one);
        }
        tag.put("scouts", scouts);
        ListTag marketRequestList = new ListTag();
        for (String requestId : marketRequests) {
            marketRequestList.add(StringTag.valueOf(requestId));
        }
        tag.put("marketRequests", marketRequestList);
        ListTag receipts = new ListTag();
        for (String key : wheatReceipts) receipts.add(StringTag.valueOf(key));
        tag.put("wheatReceipts", receipts);
        ListTag meals = new ListTag();
        for (String key : mealReceipts) meals.add(StringTag.valueOf(key));
        tag.put("mealReceipts", meals);
        ListTag marketOrderList = new ListTag();
        for (MarketOrder order : marketOrders) {
            marketOrderList.add(order.save());
        }
        tag.put("marketOrders", marketOrderList);
        TownChronicle.save(this, tag);
        CitizenRelations.save(this, tag);
        CompoundTag vaultAccountsTag = new CompoundTag();
        vaultAccounts.forEach((accountId, balance) -> vaultAccountsTag.putInt(accountId.toString(), Math.max(0, balance)));
        tag.put("vaultAccounts", vaultAccountsTag);
        ListTag vaultRequestList = new ListTag();
        for (String requestId : vaultRequests) {
            vaultRequestList.add(StringTag.valueOf(requestId));
        }
        tag.put("vaultRequests", vaultRequestList);
        ListTag vaultJournalList = new ListTag();
        for (String line : vaultJournal) {
            vaultJournalList.add(StringTag.valueOf(line));
        }
        tag.put("vaultJournal", vaultJournalList);
        tag.putBoolean("hasVaultPos", hasVaultPos);
        tag.putInt("vaultX", vaultX);
        tag.putInt("vaultY", vaultY);
        tag.putInt("vaultZ", vaultZ);
        if (vaultPending != null && !vaultPending.isEmpty()) {
            tag.put("vaultPending", vaultPending.copy());
        }
        if (marketPending != null) {
            tag.put("marketPending", marketPending.copy());
        }
        return tag;
    }

    public void rememberScout(BlockPos pos) {
        if (pos == null) {
            return;
        }
        for (BlockPos mark : scoutMarks) {
            if (mark.distSqr(pos) < 256.0D) {
                return;
            }
        }
        scoutMarks.add(pos.immutable());
        if (scoutMarks.size() > 24) {
            scoutMarks.remove(0);
        }
    }

    public BlockPos nearestScout(BlockPos from, double maxDistance) {
        BlockPos best = null;
        double bestDist = maxDistance * maxDistance;
        for (BlockPos mark : scoutMarks) {
            double dist = mark.distSqr(from);
            if (dist < bestDist) {
                bestDist = dist;
                best = mark;
            }
        }
        return best;
    }

    public static Town load(CompoundTag tag) {
        ResourceLocation dimensionId = ResourceLocation.tryParse(tag.getString("dimension"));
        if (dimensionId == null) {
            dimensionId = Level.OVERWORLD.location();
        }
        ResourceKey<Level> dimensionKey = ResourceKey.create(Registries.DIMENSION, dimensionId);
        BlockPos center = new BlockPos(tag.getInt("centerX"), tag.getInt("centerY"), tag.getInt("centerZ"));
        Town town = new Town(tag.getUUID("id"), tag.getString("name"), tag.getUUID("founder"),
                dimensionKey, center);
        town.radius = tag.getInt("radius");
        if (town.radius <= 0) {
            town.radius = CivitasData.rules().territoryRadius();
        }
        town.autoApprove = tag.getBoolean("auto");
        town.plannerStatus = tag.getString("planner");
        town.lastPlanTick = tag.getLong("lastPlan");
        town.lastMigrationTick = tag.getLong("lastMigration");
        town.lastImmigrationDay = tag.contains("lastImmigrationDay") ? tag.getLong("lastImmigrationDay") : -1L;
        town.immigrationEnabled = !tag.contains("immigrationEnabled") || tag.getBoolean("immigrationEnabled");
        town.gatheringEnabled = !tag.contains("gatheringEnabled") || tag.getBoolean("gatheringEnabled");
        town.curfewEnabled = tag.contains("curfewEnabled") && tag.getBoolean("curfewEnabled");
        town.reliefEnabled = !tag.contains("reliefEnabled") || tag.getBoolean("reliefEnabled");
        town.lastWageDay = tag.getLong("lastWageDay");
        town.wagesPaid = tag.getLong("wagesPaid");
        town.taxCollected = Math.max(0, tag.getLong("taxCollected"));
        town.wageExpense = Math.max(0, tag.getLong("wageExpense"));
        town.donationIncome = tag.contains("donationIncome") ? Math.max(0, tag.getLong("donationIncome")) : 0L;
        town.fiscalCrisisWarned = tag.contains("fiscalCrisisWarned") && tag.getBoolean("fiscalCrisisWarned");
        town.reliefExpense = tag.contains("reliefExpense") ? Math.max(0, tag.getLong("reliefExpense")) : 0L;
        town.procurementExpense = tag.contains("procurementExpense") ? Math.max(0, tag.getLong("procurementExpense")) : 0L;
        town.procurementBudget = tag.contains("procurementBudget") ? tag.getInt("procurementBudget") : -1;
        if (town.procurementBudget < 0) {
            town.procurementBudget = -1;
        }
        town.reliefBudget = tag.contains("reliefBudget") ? tag.getInt("reliefBudget") : -1;
        if (town.reliefBudget < 0) {
            town.reliefBudget = -1;
        }
        town.playerReputation.clear();
        if (tag.contains("playerReputation")) {
            for (var element : tag.getList("playerReputation", 10)) {
                CompoundTag one = (CompoundTag) element;
                if (!one.hasUUID("player")) {
                    continue;
                }
                long value = Math.max(0L, one.getLong("value"));
                if (value > 0L) {
                    town.playerReputation.put(one.getUUID("player"), value);
                }
            }
        }
        town.totalContribution = tag.getLong("totalContribution");
        town.nextCitizenVariant = tag.getInt("nextVariant");
        town.stockMigrated = tag.getBoolean("stockMigrated");
        town.innNightlyRate = tag.contains("innNightlyRate")
                ? tag.getInt("innNightlyRate")
                : CivitasData.rules().innNightlyRateDefault();
        town.treasuryYuan = Math.max(0, tag.getInt("treasuryYuan"));
        town.foundingGrant = tag.contains("foundingGrant") ? Math.max(-1, tag.getInt("foundingGrant")) : -1;
        town.marketTaxPercent = Math.max(MIN_MARKET_TAX_PERCENT, Math.min(MAX_MARKET_TAX_PERCENT,
                tag.contains("marketTaxPercent") ? tag.getInt("marketTaxPercent") : 5));
        town.colonyStyle = tag.contains("colonyStyle") ? tag.getString("colonyStyle") : CivitasData.defaultStyleId();
        if (town.colonyStyle == null || town.colonyStyle.isBlank()) {
            town.colonyStyle = CivitasData.defaultStyleId();
        }
        EraManager.loadTown(tag, town);
        DistrictManager.loadTown(tag, town);

        for (var element : tag.getList("members", 10)) {
            Member member = Member.load((CompoundTag) element);
            town.members.put(member.playerId, member);
        }
        for (var element : tag.getList("citizens", 10)) {
            CitizenRecord record = CitizenRecord.load((CompoundTag) element);
            town.citizens.put(record.entityId, record);
        }
        for (var element : tag.getList("buildings", 10)) {
            BuildingInstance building = BuildingInstance.load((CompoundTag) element);
            town.buildings.put(building.id, building);
        }
        for (var element : tag.getList("proposals", 10)) {
            Proposal proposal = Proposal.load((CompoundTag) element);
            town.proposals.put(proposal.id, proposal);
        }
        for (var element : tag.getList("supplyRequests", 10)) {
            town.supplyRequests.add(SupplyRequest.load((CompoundTag) element));
        }
        CompoundTag stockTag = tag.getCompound("stock");
        for (String key : stockTag.getAllKeys()) {
            town.stock.put(key, stockTag.getInt(key));
        }
        if (tag.contains("scouts")) {
            for (var element : tag.getList("scouts", 10)) {
                CompoundTag one = (CompoundTag) element;
                town.scoutMarks.add(new BlockPos(one.getInt("x"), one.getInt("y"), one.getInt("z")));
            }
        }
        for (var element : tag.getList("mealReceipts", 8)) town.mealReceipts.add(element.getAsString());
        for (var element : tag.getList("wheatReceipts", 8)) town.wheatReceipts.add(element.getAsString());
        for (var element : tag.getList("marketRequests", 8)) {
            town.rememberMarketRequest(element.getAsString());
        }
        for (var element : tag.getList("marketOrders", 10)) {
            MarketOrder order = MarketOrder.load((CompoundTag) element);
            if (order != null) {
                town.marketOrders.add(order);
            }
        }
        TownChronicle.load(town, tag);
        CitizenRelations.load(town, tag);
        CompoundTag vaultAccountsTag = tag.getCompound("vaultAccounts");
        for (String key : vaultAccountsTag.getAllKeys()) {
            try {
                UUID accountId = UUID.fromString(key);
                int balance = Math.max(0, vaultAccountsTag.getInt(key));
                if (balance > 0) {
                    town.vaultAccounts.put(accountId, balance);
                }
            } catch (IllegalArgumentException invalidId) {
                // Ignore malformed ledger keys; never turn them into balance.
            }
        }
        for (var element : tag.getList("vaultRequests", 8)) {
            town.rememberVaultRequest(element.getAsString());
        }
        for (var element : tag.getList("vaultJournal", 8)) {
            town.recordVaultJournal(element.getAsString());
        }
        town.hasVaultPos = tag.getBoolean("hasVaultPos");
        town.vaultX = tag.getInt("vaultX");
        town.vaultY = tag.getInt("vaultY");
        town.vaultZ = tag.getInt("vaultZ");
        if (tag.contains("vaultPending", 10)) {
            CompoundTag pending = tag.getCompound("vaultPending");
            if (!pending.isEmpty()) {
                town.vaultPending = pending.copy();
            }
        }
        if (tag.contains("marketPending")) {
            // Even an empty or malformed intent must keep the market locked.
            town.marketPending = tag.getCompound("marketPending").copy();
        }
        return town;
    }
}
