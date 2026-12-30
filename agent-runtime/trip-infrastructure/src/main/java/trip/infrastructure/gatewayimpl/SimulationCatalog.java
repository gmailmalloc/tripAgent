package trip.infrastructure.gatewayimpl;

import lombok.Value;
import trip.client.config.RuntimeFiles;
import trip.client.json.Json;
import trip.domain.dining.Restaurant;
import trip.domain.planning.TravelPolicy;
import trip.domain.trip.Attraction;

import java.util.*;

/**
 * 运行时加载的模拟供给目录，为查询工具提供可核对的业务候选和计价规则。
 */
@Value
public class SimulationCatalog {
    /**
     * 与试算、查票和确认流程共享的价格及库存规则。
     */
    private TravelPolicy policy;

    /**
     * 附加到各城市景点列表中的公共收费项目。
     */
    private List<Attraction> ticketed;
    private List<City> cities;

    /**
     * 未配置城市、景点或餐厅时使用的默认候选。
     */
    private City fallback;

    /**
     * 一座城市可匹配多个名称，并可配置按口味区分的饭店列表。
     */
    @Value
    public static class City {
        private List<String> aliases;
        private List<Attraction> attractions;
        private List<Restaurant> restaurants;

        /**
         * 按已登记口味索引的推荐结果，优先于城市通用饭店列表。
         */
        private Map<String,List<Restaurant>> preferences;
    }

    public static SimulationCatalog load() {
        return parse(RuntimeFiles.read("catalog.json"));
    }

    /**
     * 加载规则后检查默认候选、城市别名和口味配置，在提供工具查询前发现不一致。
     */
    public static SimulationCatalog parse(String raw) {
        SimulationCatalog data = Json.read(raw, SimulationCatalog.class);
        data.validateDefaults();
        data.validateCities();
        return data;
    }

    private void validateDefaults() {
        Objects.requireNonNull(policy, "缺少价格与库存");
        Objects.requireNonNull(fallback.attractions, "缺少默认景点");
        Objects.requireNonNull(fallback.restaurants, "缺少默认饭店");
        Objects.requireNonNull(ticketed, "缺少门票目录");
        validateOptions(fallback);
    }

    /**
     * 校验各城市登记的口味和别名，确保一个名称只会匹配一座城市。
     */
    private void validateCities() {
        Set<String> names = new HashSet<>();
        for (City city : cities) {
            validateOptions(city);
            if (city.aliases == null || city.aliases.isEmpty()) throw new IllegalArgumentException("缺少城市名");
            for (String name : city.aliases) {
                if (name.isBlank() || !names.add(name)) throw new IllegalArgumentException("城市别名重复或为空");
            }
        }
    }

    private void validateOptions(City city) {
        if (city.preferences != null && !policy.getDiningOptions().containsAll(city.preferences.keySet()))
            throw new IllegalArgumentException("餐厅推荐使用了未登记的偏好");
    }

    private City find(String city) {
        return cities.stream().filter(c -> c.aliases.contains(city)).findFirst().orElse(fallback);
    }

    /**
     * 按城市选择景点，填充名称中的城市占位符，再合并公共收费项目。
     */
    List<Attraction> attractions(String name) {
        List<Attraction> items = find(name).attractions;
        List<Attraction> result = new ArrayList<>();
        for (Attraction item : items == null ? fallback.attractions : items)
            result.add(new Attraction(item.getName().replace("{city}",name),item.getTheme(),item.isTicketRequired()));
        result.addAll(ticketed);
        return List.copyOf(result);
    }

    /**
     * 先按口味和城市选取饭店，再以实际目的地替换名称中的占位符。
     */
    List<Restaurant> restaurants(String name, String preference) {
        List<Restaurant> chosen = selectRestaurants(find(name), preference);
        return chosen.stream().map(r -> new Restaurant(r.getName().replace("{city}", name),
                r.getSpecialty(), r.getFlavor())).toList();
    }

    /**
     * 指定口味时依次查城市和默认口味推荐。两者都未命中时使用城市或默认通用列表。
     */
    private List<Restaurant> selectRestaurants(City city, String preference) {
        if (preference != null) {
            List<Restaurant> chosen = city.preferences == null ? null : city.preferences.get(preference);
            if (chosen == null && fallback.preferences != null) chosen = fallback.preferences.get(preference);
            if (chosen != null) return chosen;
        }
        return city.restaurants == null ? fallback.restaurants : city.restaurants;
    }
}
