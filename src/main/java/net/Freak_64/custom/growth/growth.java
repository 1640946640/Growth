package net.Freak_64.custom.growth;

import com.mchange.v2.c3p0.ComboPooledDataSource;
import java.beans.PropertyVetoException;
import java.io.File;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

/**
 * 在线等级插件主类
 * 用于跟踪玩家在线时间并自动升级
 */
public class growth extends JavaPlugin implements Listener, org.bukkit.command.CommandExecutor {
    /**
     * 插件实例
     */
    public static growth instance;
    
    /**
     * 数据库连接
     */
    private Connection connection;
    
    /**
     * 升级检查延迟（秒）
     */
    private final int delay = 60;
    
    /**
     * 更新玩家数据的预处理语句
     */
    private PreparedStatement updateData;
    
    /**
     * 检查玩家状态的预处理语句
     */
    private PreparedStatement checkStats;
    
    /**
     * 创建新玩家数据的预处理语句
     */
    private PreparedStatement newData;
    
    /**
     * 更新玩家经验值的预处理语句
     */
    private PreparedStatement updateXP;
    
    /**
     * 检查任务
     */
    private BukkitTask checkTask;
    
    /**
     * 等级经验值列表
     */
    private ArrayList<Integer> levelxp;
    
    /**
     * 玩家经验值映射
     */
    private Map<Player, Integer> map;
    
    /**
     * 玩家名称到UUID的缓存
     */
    private Map<String, String> playerNameToUuidCache = new ConcurrentHashMap<>();
    
    /**
     * 缓存过期时间（毫秒）
     */
    private final long CACHE_EXPIRATION = 24 * 60 * 60 * 1000; // 24小时
    
    /**
     * 缓存时间戳
     */
    private Map<String, Long> cacheTimestamps = new ConcurrentHashMap<>();
    
    /**
     * Debug模式
     */
    private boolean debugMode;
    
    /**
     * 构造方法
     */
    public growth() {
        this.levelxp = new ArrayList<>();
        this.map = new ConcurrentHashMap<>();
    }
    
    /**
     * 插件启用时调用
     */
    public void onEnable() {
        instance = this;
        getServer().getPluginManager().registerEvents(this, (Plugin)this);
        
        // 注册命令
        getCommand("growth").setExecutor(this);
        
        // 创建数据文件夹
        getDataFolder().mkdirs();
        File f = new File(getDataFolder(), "config.yml");
        if (!f.exists()) {
            saveDefaultConfig();
        }
        
        // 加载配置
        reloadConfig();
        this.levelxp = new ArrayList<>(getConfig().getIntegerList("levelxp"));
        Collections.sort(this.levelxp);
        this.debugMode = getConfig().getBoolean("debug", false);
        saveConfig();
        
        // 加载数据库
        loadDataBase();
        
        // 初始化PlaceholderAPI扩展
        try {
            new GrowthPH();
        } catch (Exception e) {
            getLogger().warning("PlaceholderAPI扩展初始化失败: " + e.getMessage());
        }
        
        try {
            // 准备SQL语句
            this.updateData = this.connection.prepareStatement("UPDATE growth_playerdata SET level=?, gxp=? WHERE uid=?");
            this.checkStats = this.connection.prepareStatement("SELECT gxp,level FROM growth_playerdata WHERE uid=?");
            this.newData = this.connection.prepareStatement("INSERT INTO growth_playerdata VALUES (?,0,0)");
            this.updateXP = this.connection.prepareStatement("UPDATE growth_playerdata SET gxp=? WHERE uid=?");
        } catch (SQLException e) {
            getLogger().warning("准备SQL语句失败: " + e.getMessage());
        }
        
        // 启动检查任务，每60秒执行一次
        this.checkTask = new BukkitRunnable() {
            @Override
            public void run() {
                try {
                    // 批量更新数据
                    java.sql.PreparedStatement batchUpdate = growth.this.connection.prepareStatement("UPDATE growth_playerdata SET level=?, gxp=? WHERE uid=?");
                    
                    for (Player p : growth.this.map.keySet()) {
                        // 增加玩家经验值
                        int current = growth.this.map.get(p) + 1;
                        growth.this.map.put(p, current);
                        
                        // 检查是否升级
                        for (int i = 0; i < growth.this.levelxp.size() - 1; i++) {
                            if (growth.this.levelxp.get(i) == current) {
                                try {
                                    // 添加到批量更新
                                    batchUpdate.setInt(1, i + 1);
                                    batchUpdate.setInt(2, current);
                                    batchUpdate.setString(3, p.getUniqueId().toString());
                                    batchUpdate.addBatch();
                                    
                                    // 广播升级消息
                                    final String playerName = p.getDisplayName();
                                    final int level = i + 1;
                                    final int nextLevelTime = growth.this.levelxp.get(i + 1) / 60;
                                    
                                    Bukkit.getScheduler().runTask((Plugin)growth.this, new Runnable() {
                                        @Override
                                        public void run() {
                                            Bukkit.broadcastMessage("§e【升级啦！】§a" + playerName + "§f升级到 §eLv§e§l" + level + " §f级!升到下一级还需要§e " + nextLevelTime + " §f小时");
                                        }
                                    });
                                } catch (Exception e) {
                                    growth.this.getLogger().warning("更新玩家数据失败: " + e.getMessage());
                                }
                            }
                        }
                    }
                    
                    // 执行批量更新
                    batchUpdate.executeBatch();
                    batchUpdate.close();
                } catch (SQLException e) {
                    growth.this.getLogger().warning("批量更新数据失败: " + e.getMessage());
                }
            }
        }.runTaskTimerAsynchronously((Plugin)this, 1200L, 1200L);
        
        // 启动内存清理任务，每10分钟执行一次
        new BukkitRunnable() {
            @Override
            public void run() {
                // 清理离线玩家的内存数据
                java.util.Iterator<java.util.Map.Entry<Player, Integer>> iterator = growth.this.map.entrySet().iterator();
                while (iterator.hasNext()) {
                    java.util.Map.Entry<Player, Integer> entry = iterator.next();
                    if (!entry.getKey().isOnline()) {
                        iterator.remove();
                    }
                }
                
                // 记录内存使用情况
                Runtime runtime = Runtime.getRuntime();
                long usedMemory = (runtime.totalMemory() - runtime.freeMemory()) / 1024 / 1024;
                if (debugMode) growth.this.getLogger().info("内存使用情况: " + usedMemory + " MB");
            }
        }.runTaskTimer((Plugin)this, 12000L, 12000L);
    }
    
    /**
     * 加载数据库连接
     */
    private void loadDataBase() {
        try {
            // 从配置中获取数据库信息
            String url = getConfig().getString("db.url");
            String user = getConfig().getString("db.user");
            String pw = getConfig().getString("db.password");
            
            if (url == null || user == null || pw == null) {
                getLogger().severe("数据库配置不完整，请检查config.yml文件");
                return;
            }
            
            // 创建连接池
            ComboPooledDataSource cpds = new ComboPooledDataSource();
            try {
                // 尝试使用MySQL 8.0+的驱动类
                try {
                    cpds.setDriverClass(getConfig().getString("db.class", "com.mysql.cj.jdbc.Driver"));
                } catch (PropertyVetoException e) {
                    // 如果失败，尝试使用旧版本的驱动类
                    getLogger().info("尝试使用旧版本MySQL驱动类");
                    cpds.setDriverClass("com.mysql.jdbc.Driver");
                }
            } catch (PropertyVetoException e) {
                getLogger().warning("设置数据库驱动失败: " + e.getMessage());
                return;
            }
            
            // 设置连接参数
            cpds.setJdbcUrl(url);
            cpds.setUser(user);
            cpds.setPassword(pw);
            
            // 获取连接
            this.connection = cpds.getConnection();
            
            // 创建数据表
            Statement s = this.connection.createStatement();
            s.execute("CREATE TABLE IF NOT EXISTS growth_playerdata (uid VARCHAR(36) PRIMARY KEY NOT NULL, level INT, gxp INT)");
            s.close();
            
            if (debugMode) if (debugMode) getLogger().info("数据库连接成功");
        } catch (SQLException e) {
            getLogger().severe("无法连接到数据库: " + e.getMessage());
        } catch (Exception e) {
            getLogger().severe("加载数据库失败: " + e.getMessage());
        }
    }
    
    /**
     * 玩家加入事件处理
     * @param evt 玩家加入事件
     */
    @EventHandler
    public void beginCount(PlayerJoinEvent evt) {
        // 检查玩家是否已在映射中
        if (this.map.containsKey(evt.getPlayer())) {
            return;
        }
        
        try {
            int xp = getPlayerXP(evt.getPlayer());
            this.map.put(evt.getPlayer(), xp);
        } catch (SQLException e) {
            getLogger().warning("加载玩家数据失败: " + e.getMessage());
        }
    }
    
    /**
     * 获取玩家经验值
     * @param player 玩家
     * @return 经验值
     * @throws SQLException SQL异常
     */
    private int getPlayerXP(Player player) throws SQLException {
        // 检查玩家数据
        this.checkStats.setString(1, player.getUniqueId().toString());
        ResultSet r;
        
        // 如果玩家不存在，创建新数据
        for (r = this.checkStats.executeQuery(); !r.next(); r = this.checkStats.executeQuery()) {
            this.newData.setString(1, player.getUniqueId().toString());
            this.newData.executeUpdate();
        }
        
        // 获取玩家经验值
        int xp = r.getInt(1);
        r.close();
        return xp;
    }
    
    /**
     * 插件禁用时调用
     */
    public void onDisable() {
        try {
            // 批量保存所有玩家数据
            java.sql.PreparedStatement batchUpdate = this.connection.prepareStatement("UPDATE growth_playerdata SET gxp=? WHERE uid=?");
            this.map.forEach((p, xp) -> {
                try {
                    batchUpdate.setInt(1, xp);
                    batchUpdate.setString(2, p.getUniqueId().toString());
                    batchUpdate.addBatch();
                } catch (SQLException e) {
                    getLogger().warning("批量更新数据失败: " + e.getMessage());
                }
            });
            // 执行批量更新
            batchUpdate.executeBatch();
            batchUpdate.close();
            
            // 关闭资源
            this.checkStats.close();
            this.updateData.close();
            this.updateXP.close();
            this.newData.close();
            this.connection.close();
        } catch (SQLException e) {
            getLogger().warning("插件禁用时保存数据失败: " + e.getMessage());
        }
    }
    
    /**
     * 玩家退出事件处理
     * @param evt 玩家退出事件
     * @throws SQLException SQL异常
     */
    @EventHandler
    public void syncData(PlayerQuitEvent evt) throws SQLException {
        try {
            // 保存玩家数据
            this.updateXP.setInt(1, this.map.get(evt.getPlayer()));
            this.updateXP.setString(2, evt.getPlayer().getUniqueId().toString());
            this.updateXP.executeUpdate();
            
            // 从映射中移除玩家
            this.map.remove(evt.getPlayer());
        } catch (SQLException e) {
            e.printStackTrace();
        }
    }
    
    /**
     * 获取玩家等级
     * @param p 玩家
     * @return 玩家等级
     * @throws SQLException SQL异常
     */
    public int getPlayerLevel(OfflinePlayer p) throws SQLException {
        // 检查玩家数据
        this.checkStats.setString(1, p.getUniqueId().toString());
        ResultSet r;
        
        // 如果玩家不存在，创建新数据
        for (r = this.checkStats.executeQuery(); !r.next(); r = this.checkStats.executeQuery()) {
            this.newData.setString(1, p.getUniqueId().toString());
            this.newData.executeUpdate();
        }
        
        // 获取玩家等级
        int temp = r.getInt(2);
        r.close();
        return temp;
    }
    
    /**
     * 获取等级经验值列表
     * @return 等级经验值列表
     */
    public java.util.List<Integer> getLevelxp() {
        return this.levelxp;
    }
    
    /**
     * 获取检查统计信息的预处理语句
     * @return 预处理语句
     */
    public java.sql.PreparedStatement getCheckStats() {
        return this.checkStats;
    }
    
    /**
     * 命令处理方法
     */
    @Override
    public boolean onCommand(org.bukkit.command.CommandSender sender, org.bukkit.command.Command cmd, String label, String[] args) {
        // 处理info命令，所有玩家都可以使用
        if (args.length == 1 && args[0].toLowerCase().equals("info")) {
            if (!(sender instanceof Player)) {
                sender.sendMessage("§c此命令只能由玩家执行！");
                return true;
            }
            Player player = (Player)sender;
            getOwnStats(player);
            return true;
        }
        
        // 其他命令需要管理员权限
        if (!sender.hasPermission("growth.admin")) {
            sender.sendMessage("§c你没有权限使用此命令！");
            return true;
        }
        
        // 处理命令
        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }
        
        switch (args[0].toLowerCase()) {
            case "help":
                sendHelp(sender);
                break;
            case "get":
                if (args.length == 2) {
                    getPlayerStats(sender, args[1]);
                } else {
                    sender.sendMessage("§c用法: /growth get <玩家>");
                }
                break;
            case "setxp":
                if (args.length == 3) {
                    setPlayerXP(sender, args[1], args[2]);
                } else {
                    sender.sendMessage("§c用法: /growth setxp <玩家> <经验值>");
                }
                break;
            case "setlevel":
                if (args.length == 3) {
                    setPlayerLevel(sender, args[1], args[2]);
                } else {
                    sender.sendMessage("§c用法: /growth setlevel <玩家> <等级>");
                }
                break;
            case "listall":
                int page = 1;
                if (args.length == 2) {
                    try {
                        page = Integer.parseInt(args[1]);
                        if (page < 1) {
                            page = 1;
                        }
                    } catch (NumberFormatException e) {
                        sender.sendMessage("§c页码必须是正整数！");
                        return true;
                    }
                }
                listAllPlayers(sender, page);
                break;
            default:
                sendHelp(sender);
                break;
        }
        
        return true;
    }
    
    /**
     * 发送帮助信息
     */
    private void sendHelp(org.bukkit.command.CommandSender sender) {
        sender.sendMessage("§a===== Growth 插件帮助 =====");
        sender.sendMessage("§e/growth help §f- 显示帮助信息");
        sender.sendMessage("§e/growth info §f- 查看自己的等级和经验值");
        sender.sendMessage("§e/growth get <玩家> §f- 查看玩家的等级和经验值");
        sender.sendMessage("§e/growth setxp <玩家> <经验值> §f- 设置玩家的经验值");
        sender.sendMessage("§e/growth setlevel <玩家> <等级> §f- 设置玩家的等级");
        sender.sendMessage("§e/growth listall [页码] §f- 查看玩家经验值排名（分页）");
        sender.sendMessage("§a=======================");
    }
    
    /**
     * 查看自己的等级信息
     */
    private void getOwnStats(Player player) {
        try {
            // 检查玩家数据
            this.checkStats.setString(1, player.getUniqueId().toString());
            ResultSet r = this.checkStats.executeQuery();
            
            if (r.next()) {
                int level = r.getInt(2);
                int xp = r.getInt(1);
                
                player.sendMessage("§a===== 你的等级信息 =====");
                player.sendMessage("§e等级: §f" + level);
                player.sendMessage("§e经验值: §f" + xp);
                player.sendMessage("§e在线时间: §f" + (xp / 60) + " 分钟");
                
                // 计算下一等级所需时间
                if (level < this.levelxp.size()) {
                    int nextLevelXp = this.levelxp.get(level);
                    int remainingXp = nextLevelXp - xp;
                    int remainingMinutes = remainingXp / 60;
                    player.sendMessage("§e升级到下一等级还需: §f" + remainingMinutes + " 分钟");
                } else {
                    player.sendMessage("§e你已达到最高等级！");
                }
                player.sendMessage("§a=======================");
            } else {
                player.sendMessage("§c你还没有等级数据！");
            }
            r.close();
        } catch (Exception e) {
            player.sendMessage("§c获取等级信息失败: " + e.getMessage());
        }
    }
    
    /**
     * 获取玩家统计信息
     */
    private void getPlayerStats(org.bukkit.command.CommandSender sender, String playerName) {
        long startTime = System.currentTimeMillis();
        if (debugMode) getLogger().info("[Growth] 开始执行 getPlayerStats 命令，玩家名: " + playerName + ", 开始时间: " + startTime);
        
        // 异步执行查询，避免阻塞主线程
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try {
                long asyncStartTime = System.currentTimeMillis();
                if (debugMode) getLogger().info("[Growth] 进入异步线程，时间: " + asyncStartTime + ", 耗时: " + (asyncStartTime - startTime) + "ms");
                
                // 先尝试获取在线玩家（最快，无网络请求）
                long getPlayerStartTime = System.currentTimeMillis();
                Player onlinePlayer = Bukkit.getPlayer(playerName);
                long getPlayerEndTime = System.currentTimeMillis();
                if (debugMode) getLogger().info("[Growth] 获取在线玩家，耗时: " + (getPlayerEndTime - getPlayerStartTime) + "ms");
                
                if (onlinePlayer != null) {
                    // 玩家在线，直接使用
                    String uuid = onlinePlayer.getUniqueId().toString();
                    String name = onlinePlayer.getName();
                    
                    long dbQueryStartTime = System.currentTimeMillis();
                    this.checkStats.setString(1, uuid);
                    ResultSet r = this.checkStats.executeQuery();
                    long dbQueryEndTime = System.currentTimeMillis();
                    if (debugMode) getLogger().info("[Growth] 数据库查询，耗时: " + (dbQueryEndTime - dbQueryStartTime) + "ms");
                    
                    if (r.next()) {
                        int level = r.getInt(2);
                        int xp = r.getInt(1);
                        final String finalName = name;
                        
                        long sendMessageStartTime = System.currentTimeMillis();
                        Bukkit.getScheduler().runTask(this, () -> {
                            sender.sendMessage("§a玩家 §e" + finalName + " §a的统计信息:");
                            sender.sendMessage("§e等级: §f" + level);
                            sender.sendMessage("§e经验值: §f" + xp);
                            sender.sendMessage("§e在线时间: §f" + (xp / 60) + " 分钟");
                            long sendMessageEndTime = System.currentTimeMillis();
                            if (debugMode) getLogger().info("[Growth] 发送消息，耗时: " + (sendMessageEndTime - sendMessageStartTime) + "ms");
                        });
                    } else {
                        final String finalName = name;
                        Bukkit.getScheduler().runTask(this, () -> {
                            sender.sendMessage("§c该玩家 §e" + finalName + " §c还没有数据！");
                        });
                    }
                    r.close();
                    long endTime = System.currentTimeMillis();
                    long totalTime = endTime - startTime;
                    if (debugMode) getLogger().info("[Growth] getPlayerStats 命令执行完成，总耗时: " + totalTime + "ms");
                    
                    // 在游戏内显示耗时信息
                    Bukkit.getScheduler().runTask(this, () -> {
                        sender.sendMessage("§a[Growth] 命令执行耗时: §e" + totalTime + "ms");
                    });
                    return;
                }
                
                // 尝试从在线玩家列表中查找（避免网络请求）
                long loopStartTime = System.currentTimeMillis();
                // 兼容不同版本的Bukkit API
                java.util.Collection<? extends Player> onlinePlayers;
                try {
                    // 尝试使用1.8+的方法（返回Collection）
                    Object result = Bukkit.getOnlinePlayers();
                    if (result instanceof java.util.Collection) {
                        onlinePlayers = (java.util.Collection<? extends Player>) result;
                    } else {
                        // 1.7.10版本使用数组
                        Player[] playersArray = (Player[]) result;
                        onlinePlayers = java.util.Arrays.asList(playersArray);
                    }
                } catch (Exception e) {
                    //  fallback to empty collection
                    onlinePlayers = java.util.Collections.emptyList();
                }
                
                for (Player p : onlinePlayers) {
                    if (p.getName().equalsIgnoreCase(playerName)) {
                        String uuid = p.getUniqueId().toString();
                        String name = p.getName();
                        
                        long dbQueryStartTime = System.currentTimeMillis();
                        this.checkStats.setString(1, uuid);
                        ResultSet r = this.checkStats.executeQuery();
                        long dbQueryEndTime = System.currentTimeMillis();
                        if (debugMode) getLogger().info("[Growth] 数据库查询，耗时: " + (dbQueryEndTime - dbQueryStartTime) + "ms");
                        
                        if (r.next()) {
                            int level = r.getInt(2);
                            int xp = r.getInt(1);
                            final String finalName = name;
                            
                            Bukkit.getScheduler().runTask(this, () -> {
                                sender.sendMessage("§a玩家 §e" + finalName + " §a的统计信息:");
                                sender.sendMessage("§e等级: §f" + level);
                                sender.sendMessage("§e经验值: §f" + xp);
                                sender.sendMessage("§e在线时间: §f" + (xp / 60) + " 分钟");
                            });
                        } else {
                            final String finalName = name;
                            Bukkit.getScheduler().runTask(this, () -> {
                                sender.sendMessage("§c该玩家 §e" + finalName + " §c还没有数据！");
                            });
                        }
                        r.close();
                        long endTime = System.currentTimeMillis();
                        long totalTime = endTime - startTime;
                        if (debugMode) getLogger().info("[Growth] getPlayerStats 命令执行完成，总耗时: " + totalTime + "ms");
                        
                        // 在游戏内显示耗时信息
                        Bukkit.getScheduler().runTask(this, () -> {
                            sender.sendMessage("§a[Growth] 命令执行耗时: §e" + totalTime + "ms");
                        });
                        return;
                    }
                }
                long loopEndTime = System.currentTimeMillis();
                if (debugMode) getLogger().info("[Growth] 遍历在线玩家列表，耗时: " + (loopEndTime - loopStartTime) + "ms");
                
                // 最后的尝试：使用缓存或Bukkit.getOfflinePlayer（可能会有网络请求）
                try {
                    String uuid = null;
                    String name = null;
                    OfflinePlayer player = null;
                    
                    // 尝试从缓存中获取UUID
                    long cacheCheckStartTime = System.currentTimeMillis();
                    String cachedUuid = playerNameToUuidCache.get(playerName.toLowerCase());
                    long currentTime = System.currentTimeMillis();
                    
                    if (cachedUuid != null && cacheTimestamps.containsKey(playerName.toLowerCase()) && currentTime - cacheTimestamps.get(playerName.toLowerCase()) < CACHE_EXPIRATION) {
                        // 缓存有效，直接使用
                        uuid = cachedUuid;
                        if (debugMode) getLogger().info("[Growth] 从缓存获取玩家UUID: " + uuid);
                    } else {
                        // 缓存无效，使用Bukkit.getOfflinePlayer
                        long getOfflinePlayerStartTime = System.currentTimeMillis();
                        player = Bukkit.getOfflinePlayer(playerName);
                        long getOfflinePlayerEndTime = System.currentTimeMillis();
                        if (debugMode) getLogger().info("[Growth] 获取离线玩家，耗时: " + (getOfflinePlayerEndTime - getOfflinePlayerStartTime) + "ms");
                        
                        if (player.hasPlayedBefore()) {
                            uuid = player.getUniqueId().toString();
                            name = player.getName();
                            
                            // 更新缓存
                            playerNameToUuidCache.put(playerName.toLowerCase(), uuid);
                            cacheTimestamps.put(playerName.toLowerCase(), currentTime);
                            if (debugMode) getLogger().info("[Growth] 更新玩家缓存: " + playerName + " -> " + uuid);
                        }
                    }
                    long cacheCheckEndTime = System.currentTimeMillis();
                    if (debugMode) getLogger().info("[Growth] 缓存检查，耗时: " + (cacheCheckEndTime - cacheCheckStartTime) + "ms");
                    
                    if (uuid != null) {
                        // 如果从缓存获取了UUID，尝试获取玩家名称
                        if (name == null) {
                            try {
                                player = Bukkit.getOfflinePlayer(java.util.UUID.fromString(uuid));
                                name = player.getName() != null ? player.getName() : playerName;
                            } catch (Exception e) {
                                name = playerName;
                            }
                        }
                        
                        long dbQueryStartTime = System.currentTimeMillis();
                        this.checkStats.setString(1, uuid);
                        ResultSet r = this.checkStats.executeQuery();
                        long dbQueryEndTime = System.currentTimeMillis();
                        if (debugMode) getLogger().info("[Growth] 数据库查询，耗时: " + (dbQueryEndTime - dbQueryStartTime) + "ms");
                        
                        if (r.next()) {
                            int level = r.getInt(2);
                            int xp = r.getInt(1);
                            final String finalName = name != null ? name : playerName;
                            
                            Bukkit.getScheduler().runTask(this, () -> {
                                sender.sendMessage("§a玩家 §e" + finalName + " §a的统计信息:");
                                sender.sendMessage("§e等级: §f" + level);
                                sender.sendMessage("§e经验值: §f" + xp);
                                sender.sendMessage("§e在线时间: §f" + (xp / 60) + " 分钟");
                            });
                        } else {
                            final String finalName = name != null ? name : playerName;
                            Bukkit.getScheduler().runTask(this, () -> {
                                sender.sendMessage("§c该玩家 §e" + finalName + " §c还没有数据！");
                            });
                        }
                        r.close();
                    } else {
                        Bukkit.getScheduler().runTask(this, () -> {
                            sender.sendMessage("§c该玩家不存在！");
                        });
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                    Bukkit.getScheduler().runTask(this, () -> {
                        sender.sendMessage("§c获取玩家信息失败: " + e.getMessage());
                    });
                }
                
                long endTime = System.currentTimeMillis();
                long totalTime = endTime - startTime;
                if (debugMode) getLogger().info("[Growth] getPlayerStats 命令执行完成，总耗时: " + totalTime + "ms");
                
                // 在游戏内显示耗时信息
                Bukkit.getScheduler().runTask(this, () -> {
                    sender.sendMessage("§a[Growth] 命令执行耗时: §e" + totalTime + "ms");
                });
            } catch (Exception e) {
                e.printStackTrace();
                Bukkit.getScheduler().runTask(this, () -> {
                    sender.sendMessage("§c获取玩家信息失败: " + e.getMessage());
                });
                long endTime = System.currentTimeMillis();
                if (debugMode) getLogger().info("[Growth] getPlayerStats 命令执行失败，总耗时: " + (endTime - startTime) + "ms");
            }
        });
    }
    
    /**
     * 设置玩家经验值
     */
    private void setPlayerXP(org.bukkit.command.CommandSender sender, String playerName, String xpStr) {
        long startTime = System.currentTimeMillis();
        if (debugMode) getLogger().info("[Growth] 开始执行 setPlayerXP 命令，玩家名: " + playerName + ", 经验值: " + xpStr + ", 开始时间: " + startTime);
        
        try {
            final int xp = Integer.parseInt(xpStr);
            if (xp < 0) {
                sender.sendMessage("§c经验值不能为负数！");
                long endTime = System.currentTimeMillis();
                if (debugMode) getLogger().info("[Growth] setPlayerXP 命令执行失败，总耗时: " + (endTime - startTime) + "ms");
                return;
            }
            
            // 异步执行操作，避免阻塞主线程
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
                try {
                    long asyncStartTime = System.currentTimeMillis();
                    if (debugMode) getLogger().info("[Growth] 进入异步线程，时间: " + asyncStartTime + ", 耗时: " + (asyncStartTime - startTime) + "ms");
                    
                    OfflinePlayer player = null;
                    String uuid = null;
                    String name = null;
                    
                    // 先尝试获取在线玩家（最快，无网络请求）
                    long getPlayerStartTime = System.currentTimeMillis();
                    Player onlinePlayer = Bukkit.getPlayer(playerName);
                    long getPlayerEndTime = System.currentTimeMillis();
                    if (debugMode) getLogger().info("[Growth] 获取在线玩家，耗时: " + (getPlayerEndTime - getPlayerStartTime) + "ms");
                    
                    if (onlinePlayer != null) {
                        player = onlinePlayer;
                        uuid = onlinePlayer.getUniqueId().toString();
                        name = onlinePlayer.getName();
                    } else {
                        // 玩家不在线，尝试从在线玩家列表中查找（避免网络请求）
                        long loopStartTime = System.currentTimeMillis();
                        // 兼容不同版本的Bukkit API
                        java.util.Collection<? extends Player> onlinePlayers;
                        try {
                            // 尝试使用1.8+的方法（返回Collection）
                            Object result = Bukkit.getOnlinePlayers();
                            if (result instanceof java.util.Collection) {
                                onlinePlayers = (java.util.Collection<? extends Player>) result;
                            } else {
                                // 1.7.10版本使用数组
                                Player[] playersArray = (Player[]) result;
                                onlinePlayers = java.util.Arrays.asList(playersArray);
                            }
                        } catch (Exception e) {
                            //  fallback to empty collection
                            onlinePlayers = java.util.Collections.emptyList();
                        }
                        
                        for (Player p : onlinePlayers) {
                            if (p.getName().equalsIgnoreCase(playerName)) {
                                player = p;
                                uuid = p.getUniqueId().toString();
                                name = p.getName();
                                break;
                            }
                        }
                        long loopEndTime = System.currentTimeMillis();
                        if (debugMode) getLogger().info("[Growth] 遍历在线玩家列表，耗时: " + (loopEndTime - loopStartTime) + "ms");
                        
                        // 如果没找到，使用缓存或Bukkit.getOfflinePlayer（可能会有网络请求）
                        if (player == null) {
                            long cacheCheckStartTime = System.currentTimeMillis();
                            String cachedUuid = playerNameToUuidCache.get(playerName.toLowerCase());
                            long currentTime = System.currentTimeMillis();
                            
                            if (cachedUuid != null && cacheTimestamps.containsKey(playerName.toLowerCase()) && currentTime - cacheTimestamps.get(playerName.toLowerCase()) < CACHE_EXPIRATION) {
                                // 缓存有效，直接使用
                                uuid = cachedUuid;
                                if (debugMode) getLogger().info("[Growth] 从缓存获取玩家UUID: " + uuid);
                                
                                // 尝试获取玩家名称
                                try {
                                    OfflinePlayer p = Bukkit.getOfflinePlayer(java.util.UUID.fromString(uuid));
                                    name = p.getName() != null ? p.getName() : playerName;
                                    player = p;
                                } catch (Exception e) {
                                    name = playerName;
                                }
                            } else {
                                // 缓存无效，使用Bukkit.getOfflinePlayer
                                long getOfflinePlayerStartTime = System.currentTimeMillis();
                                OfflinePlayer p = Bukkit.getOfflinePlayer(playerName);
                                long getOfflinePlayerEndTime = System.currentTimeMillis();
                                if (debugMode) getLogger().info("[Growth] 获取离线玩家，耗时: " + (getOfflinePlayerEndTime - getOfflinePlayerStartTime) + "ms");
                                
                                if (p.hasPlayedBefore()) {
                                    player = p;
                                    uuid = p.getUniqueId().toString();
                                    name = p.getName();
                                    
                                    // 更新缓存
                                    playerNameToUuidCache.put(playerName.toLowerCase(), uuid);
                                    cacheTimestamps.put(playerName.toLowerCase(), currentTime);
                                    if (debugMode) getLogger().info("[Growth] 更新玩家缓存: " + playerName + " -> " + uuid);
                                }
                            }
                            long cacheCheckEndTime = System.currentTimeMillis();
                            if (debugMode) getLogger().info("[Growth] 缓存检查，耗时: " + (cacheCheckEndTime - cacheCheckStartTime) + "ms");
                        }
                    }
                    
                    if (player == null || uuid == null) {
                        Bukkit.getScheduler().runTask(this, () -> {
                            sender.sendMessage("§c该玩家不存在！");
                        });
                        long endTime = System.currentTimeMillis();
                        if (debugMode) getLogger().info("[Growth] setPlayerXP 命令执行失败，总耗时: " + (endTime - startTime) + "ms");
                        return;
                    }
                    
                    // 更新数据库
                    long updateXpStartTime = System.currentTimeMillis();
                    this.updateXP.setInt(1, xp);
                    this.updateXP.setString(2, uuid);
                    this.updateXP.executeUpdate();
                    long updateXpEndTime = System.currentTimeMillis();
                    if (debugMode) getLogger().info("[Growth] 更新经验值，耗时: " + (updateXpEndTime - updateXpStartTime) + "ms");
                    
                    // 更新在线玩家的缓存
                    Player onlinePlayerFinal = player.getPlayer();
                    if (onlinePlayerFinal != null && this.map.containsKey(onlinePlayerFinal)) {
                        this.map.put(onlinePlayerFinal, xp);
                    }
                    
                    // 计算等级
                    long calculateLevelStartTime = System.currentTimeMillis();
                    int levelValue = 0;
                    for (int i = 0; i < this.levelxp.size(); i++) {
                        if (xp >= this.levelxp.get(i)) {
                            levelValue = i + 1;
                        } else {
                            break;
                        }
                    }
                    final int level = levelValue;
                    final String finalName = name != null ? name : playerName;
                    long calculateLevelEndTime = System.currentTimeMillis();
                    if (debugMode) getLogger().info("[Growth] 计算等级，耗时: " + (calculateLevelEndTime - calculateLevelStartTime) + "ms");
                    
                    // 更新等级
                    long updateLevelStartTime = System.currentTimeMillis();
                    this.updateData.setInt(1, level);
                    this.updateData.setInt(2, xp);
                    this.updateData.setString(3, uuid);
                    this.updateData.executeUpdate();
                    long updateLevelEndTime = System.currentTimeMillis();
                    if (debugMode) getLogger().info("[Growth] 更新等级，耗时: " + (updateLevelEndTime - updateLevelStartTime) + "ms");
                    
                    Bukkit.getScheduler().runTask(this, () -> {
                        sender.sendMessage("§a已成功设置玩家 §e" + finalName + " §a的经验值为 §e" + xp + " §a(等级: §e" + level + "§a)");
                    });
                    
                    long endTime = System.currentTimeMillis();
                    long totalTime = endTime - startTime;
                    if (debugMode) getLogger().info("[Growth] setPlayerXP 命令执行完成，总耗时: " + totalTime + "ms");
                    
                    // 在游戏内显示耗时信息
                    Bukkit.getScheduler().runTask(this, () -> {
                        sender.sendMessage("§a[Growth] 命令执行耗时: §e" + totalTime + "ms");
                    });
                } catch (Exception e) {
                    e.printStackTrace();
                    Bukkit.getScheduler().runTask(this, () -> {
                        sender.sendMessage("§c设置经验值失败: " + e.getMessage());
                    });
                    long endTime = System.currentTimeMillis();
                    if (debugMode) getLogger().info("[Growth] setPlayerXP 命令执行失败，总耗时: " + (endTime - startTime) + "ms");
                }
            });
        } catch (NumberFormatException e) {
            sender.sendMessage("§c请输入有效的经验值！");
            long endTime = System.currentTimeMillis();
            if (debugMode) getLogger().info("[Growth] setPlayerXP 命令执行失败，总耗时: " + (endTime - startTime) + "ms");
        }
    }
    
    /**
     * 设置玩家等级
     */
    private void setPlayerLevel(org.bukkit.command.CommandSender sender, String playerName, String levelStr) {
        long startTime = System.currentTimeMillis();
        if (debugMode) getLogger().info("[Growth] 开始执行 setPlayerLevel 命令，玩家名: " + playerName + ", 等级: " + levelStr + ", 开始时间: " + startTime);
        
        try {
            final int level = Integer.parseInt(levelStr);
            if (level < 0) {
                sender.sendMessage("§c等级不能为负数！");
                long endTime = System.currentTimeMillis();
                if (debugMode) getLogger().info("[Growth] setPlayerLevel 命令执行失败，总耗时: " + (endTime - startTime) + "ms");
                return;
            }
            
            // 计算对应等级的经验值
            long calculateXpStartTime = System.currentTimeMillis();
            int xpValue = 0;
            if (level > 0 && level <= this.levelxp.size()) {
                xpValue = this.levelxp.get(level - 1);
            } else if (level > this.levelxp.size()) {
                xpValue = this.levelxp.get(this.levelxp.size() - 1);
            }
            final int finalXp = xpValue;
            long calculateXpEndTime = System.currentTimeMillis();
            if (debugMode) getLogger().info("[Growth] 计算经验值，耗时: " + (calculateXpEndTime - calculateXpStartTime) + "ms");
            
            // 异步执行操作，避免阻塞主线程
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
                try {
                    long asyncStartTime = System.currentTimeMillis();
                    if (debugMode) getLogger().info("[Growth] 进入异步线程，时间: " + asyncStartTime + ", 耗时: " + (asyncStartTime - startTime) + "ms");
                    
                    OfflinePlayer player = null;
                    String uuid = null;
                    String name = null;
                    
                    // 先尝试获取在线玩家（最快，无网络请求）
                    long getPlayerStartTime = System.currentTimeMillis();
                    Player onlinePlayer = Bukkit.getPlayer(playerName);
                    long getPlayerEndTime = System.currentTimeMillis();
                    if (debugMode) getLogger().info("[Growth] 获取在线玩家，耗时: " + (getPlayerEndTime - getPlayerStartTime) + "ms");
                    
                    if (onlinePlayer != null) {
                        player = onlinePlayer;
                        uuid = onlinePlayer.getUniqueId().toString();
                        name = onlinePlayer.getName();
                    } else {
                        // 玩家不在线，尝试从在线玩家列表中查找（避免网络请求）
                        long loopStartTime = System.currentTimeMillis();
                        // 兼容不同版本的Bukkit API
                        java.util.Collection<? extends Player> onlinePlayers;
                        try {
                            // 尝试使用1.8+的方法（返回Collection）
                            Object result = Bukkit.getOnlinePlayers();
                            if (result instanceof java.util.Collection) {
                                onlinePlayers = (java.util.Collection<? extends Player>) result;
                            } else {
                                // 1.7.10版本使用数组
                                Player[] playersArray = (Player[]) result;
                                onlinePlayers = java.util.Arrays.asList(playersArray);
                            }
                        } catch (Exception e) {
                            //  fallback to empty collection
                            onlinePlayers = java.util.Collections.emptyList();
                        }
                        
                        for (Player p : onlinePlayers) {
                            if (p.getName().equalsIgnoreCase(playerName)) {
                                player = p;
                                uuid = p.getUniqueId().toString();
                                name = p.getName();
                                break;
                            }
                        }
                        long loopEndTime = System.currentTimeMillis();
                        if (debugMode) getLogger().info("[Growth] 遍历在线玩家列表，耗时: " + (loopEndTime - loopStartTime) + "ms");
                        
                        // 如果没找到，使用缓存或Bukkit.getOfflinePlayer（可能会有网络请求）
                        if (player == null) {
                            long cacheCheckStartTime = System.currentTimeMillis();
                            String cachedUuid = playerNameToUuidCache.get(playerName.toLowerCase());
                            long currentTime = System.currentTimeMillis();
                            
                            if (cachedUuid != null && cacheTimestamps.containsKey(playerName.toLowerCase()) && currentTime - cacheTimestamps.get(playerName.toLowerCase()) < CACHE_EXPIRATION) {
                                // 缓存有效，直接使用
                                uuid = cachedUuid;
                                if (debugMode) getLogger().info("[Growth] 从缓存获取玩家UUID: " + uuid);
                                
                                // 尝试获取玩家名称
                                try {
                                    OfflinePlayer p = Bukkit.getOfflinePlayer(java.util.UUID.fromString(uuid));
                                    name = p.getName() != null ? p.getName() : playerName;
                                    player = p;
                                } catch (Exception e) {
                                    name = playerName;
                                }
                            } else {
                                // 缓存无效，使用Bukkit.getOfflinePlayer
                                long getOfflinePlayerStartTime = System.currentTimeMillis();
                                OfflinePlayer p = Bukkit.getOfflinePlayer(playerName);
                                long getOfflinePlayerEndTime = System.currentTimeMillis();
                                if (debugMode) getLogger().info("[Growth] 获取离线玩家，耗时: " + (getOfflinePlayerEndTime - getOfflinePlayerStartTime) + "ms");
                                
                                if (p.hasPlayedBefore()) {
                                    player = p;
                                    uuid = p.getUniqueId().toString();
                                    name = p.getName();
                                    
                                    // 更新缓存
                                    playerNameToUuidCache.put(playerName.toLowerCase(), uuid);
                                    cacheTimestamps.put(playerName.toLowerCase(), currentTime);
                                    if (debugMode) getLogger().info("[Growth] 更新玩家缓存: " + playerName + " -> " + uuid);
                                }
                            }
                            long cacheCheckEndTime = System.currentTimeMillis();
                            if (debugMode) getLogger().info("[Growth] 缓存检查，耗时: " + (cacheCheckEndTime - cacheCheckStartTime) + "ms");
                        }
                    }
                    
                    if (player == null || uuid == null) {
                        Bukkit.getScheduler().runTask(this, () -> {
                            sender.sendMessage("§c该玩家不存在！");
                        });
                        long endTime = System.currentTimeMillis();
                        if (debugMode) getLogger().info("[Growth] setPlayerLevel 命令执行失败，总耗时: " + (endTime - startTime) + "ms");
                        return;
                    }
                    
                    // 更新数据库
                    long updateDbStartTime = System.currentTimeMillis();
                    this.updateData.setInt(1, level);
                    this.updateData.setInt(2, finalXp);
                    this.updateData.setString(3, uuid);
                    this.updateData.executeUpdate();
                    long updateDbEndTime = System.currentTimeMillis();
                    if (debugMode) getLogger().info("[Growth] 更新数据库，耗时: " + (updateDbEndTime - updateDbStartTime) + "ms");
                    
                    // 更新在线玩家的缓存
                    Player onlinePlayerFinal = player.getPlayer();
                    if (onlinePlayerFinal != null && this.map.containsKey(onlinePlayerFinal)) {
                        this.map.put(onlinePlayerFinal, finalXp);
                    }
                    
                    final String finalName = name != null ? name : playerName;
                    
                    Bukkit.getScheduler().runTask(this, () -> {
                        sender.sendMessage("§a已成功设置玩家 §e" + finalName + " §a的等级为 §e" + level + " §a(经验值: §e" + finalXp + "§a)");
                    });
                    
                    long endTime = System.currentTimeMillis();
                    long totalTime = endTime - startTime;
                    if (debugMode) getLogger().info("[Growth] setPlayerLevel 命令执行完成，总耗时: " + totalTime + "ms");
                    
                    // 在游戏内显示耗时信息
                    Bukkit.getScheduler().runTask(this, () -> {
                        sender.sendMessage("§a[Growth] 命令执行耗时: §e" + totalTime + "ms");
                    });
                } catch (Exception e) {
                    e.printStackTrace();
                    Bukkit.getScheduler().runTask(this, () -> {
                        sender.sendMessage("§c设置等级失败: " + e.getMessage());
                    });
                    long endTime = System.currentTimeMillis();
                    if (debugMode) getLogger().info("[Growth] setPlayerLevel 命令执行失败，总耗时: " + (endTime - startTime) + "ms");
                }
            });
        } catch (NumberFormatException e) {
            sender.sendMessage("§c请输入有效的等级！");
            long endTime = System.currentTimeMillis();
            if (debugMode) getLogger().info("[Growth] setPlayerLevel 命令执行失败，总耗时: " + (endTime - startTime) + "ms");
        }
    }
    
    /**
     * 列出所有玩家的经验值排名（分页）
     */
    private void listAllPlayers(org.bukkit.command.CommandSender sender, int page) {
        long startTime = System.currentTimeMillis();
        if (debugMode) getLogger().info("[Growth] 开始执行 listAllPlayers 命令，页码: " + page + ", 开始时间: " + startTime);
        
        try {
            // 每页显示10条记录
            int pageSize = 10;
            int offset = (page - 1) * pageSize;
            
            // 查询玩家排名数据
            long queryStartTime = System.currentTimeMillis();
            Statement statement = this.connection.createStatement();
            // 按经验值降序排列，使用LIMIT进行分页
            ResultSet rs = statement.executeQuery("SELECT uid, level, gxp FROM growth_playerdata ORDER BY gxp DESC LIMIT " + offset + ", " + pageSize);
            
            // 查询总记录数
            Statement countStatement = this.connection.createStatement();
            ResultSet countRs = countStatement.executeQuery("SELECT COUNT(*) FROM growth_playerdata");
            int totalPlayers = 0;
            if (countRs.next()) {
                totalPlayers = countRs.getInt(1);
            }
            countRs.close();
            countStatement.close();
            long queryEndTime = System.currentTimeMillis();
            if (debugMode) getLogger().info("[Growth] 数据库查询，耗时: " + (queryEndTime - queryStartTime) + "ms");
            
            // 计算总页数
            int totalPages = (totalPlayers + pageSize - 1) / pageSize;
            
            // 发送排名信息
            sender.sendMessage("§a===== 玩家经验值排名 (第 " + page + "/" + totalPages + " 页) =====");
            
            int rank = offset + 1;
            boolean hasData = false;
            
            long processStartTime = System.currentTimeMillis();
            while (rs.next()) {
                hasData = true;
                String uid = rs.getString("uid");
                int level = rs.getInt("level");
                int gxp = rs.getInt("gxp");
                
                // 获取玩家名称
                OfflinePlayer player = Bukkit.getOfflinePlayer(java.util.UUID.fromString(uid));
                String playerName = player.getName() != null ? player.getName() : "未知玩家";
                
                // 计算在线时间
                int onlineMinutes = gxp / 60;
                int onlineHours = onlineMinutes / 60;
                int remainingMinutes = onlineMinutes % 60;
                
                sender.sendMessage("§e" + rank + ". §a" + playerName + " §f- 等级: §e" + level + " §f- 经验值: §e" + gxp + " §f- 在线时间: §e" + onlineHours + "h " + remainingMinutes + "m");
                rank++;
            }
            long processEndTime = System.currentTimeMillis();
            if (debugMode) getLogger().info("[Growth] 处理结果，耗时: " + (processEndTime - processStartTime) + "ms");
            
            rs.close();
            statement.close();
            
            if (!hasData) {
                sender.sendMessage("§c当前页没有数据！");
            }
            
            // 发送分页信息
            sender.sendMessage("§a=======================");
            if (page > 1) {
                sender.sendMessage("§e/growth listall " + (page - 1) + " §f- 上一页");
            }
            if (page < totalPages) {
                sender.sendMessage("§e/growth listall " + (page + 1) + " §f- 下一页");
            }
            
            long endTime = System.currentTimeMillis();
            long totalTime = endTime - startTime;
            if (debugMode) getLogger().info("[Growth] listAllPlayers 命令执行完成，总耗时: " + totalTime + "ms");
            
            // 在游戏内显示耗时信息
            Bukkit.getScheduler().runTask(this, () -> {
                sender.sendMessage("§a[Growth] 命令执行耗时: §e" + totalTime + "ms");
            });
        } catch (Exception e) {
            e.printStackTrace();
            sender.sendMessage("§c获取排名失败: " + e.getMessage());
            long endTime = System.currentTimeMillis();
            if (debugMode) getLogger().info("[Growth] listAllPlayers 命令执行失败，总耗时: " + (endTime - startTime) + "ms");
        }
    }
}


