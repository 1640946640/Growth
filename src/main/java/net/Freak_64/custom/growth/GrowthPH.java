package net.Freak_64.custom.growth;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;

/**
 * PlaceholderAPI扩展类
 * 用于提供玩家等级的占位符
 */
public class GrowthPH extends PlaceholderExpansion {
    
    /**
     * 构造方法
     */
    public GrowthPH() {
        // 检查PlaceholderAPI是否存在
        if (growth.instance.getServer().getPluginManager().getPlugin("PlaceholderAPI") != null) {
            growth.instance.getLogger().info("检测到PlaceholderAPI插件，开始初始化扩展...");
            // 注册扩展
            if (register()) {
                growth.instance.getLogger().info("成功注册PlaceholderAPI扩展");
                growth.instance.getLogger().info("可用的占位符: %growth_level%, %growth_xp%, %growth_time%, %growth_next_level%");
            } else {
                growth.instance.getLogger().warning("注册PlaceholderAPI扩展失败");
            }
        } else {
            growth.instance.getLogger().info("未检测到PlaceholderAPI插件，跳过扩展初始化");
        }
    }
    
    @Override
    public String getIdentifier() {
        return "growth";
    }
    
    @Override
    public String getAuthor() {
        return "Freak_64";
    }
    
    @Override
    public String getVersion() {
        return "1.0";
    }
    
    @Override
    public boolean persist() {
        return true;
    }
    
    @Override
    public String onRequest(OfflinePlayer player, String identifier) {
        if (player == null) {
            return "";
        }
        
        try {
            // 检查玩家数据
            growth.instance.getCheckStats().setString(1, player.getUniqueId().toString());
            java.sql.ResultSet r = growth.instance.getCheckStats().executeQuery();
            
            if (r.next()) {
                int level = r.getInt(2);
                int xp = r.getInt(1);
                String result = "";
                
                switch (identifier) {
                    case "level":
                        result = String.valueOf(level);
                        break;
                    case "xp":
                        result = String.valueOf(xp);
                        break;
                    case "time":
                        result = String.valueOf(xp / 60) + "分钟";
                        break;
                    case "next_level":
                        result = getNextLevelTime(xp, level);
                        break;
                    default:
                        result = "";
                        break;
                }
                
                r.close();
                return result;
            }
            r.close();
        } catch (Exception e) {
            growth.instance.getLogger().warning("处理占位符请求失败: " + e.getMessage());
        }
        
        return "";
    }
    
    /**
     * 获取下一等级所需的时间
     */
    private String getNextLevelTime(int currentXp, int currentLevel) {
        if (currentLevel >= growth.instance.getLevelxp().size()) {
            return "已达到最高等级";
        }
        
        int nextLevelXp = growth.instance.getLevelxp().get(currentLevel);
        int remainingXp = nextLevelXp - currentXp;
        int remainingMinutes = remainingXp / 60;
        
        return String.valueOf(remainingMinutes) + "分钟";
    }
}