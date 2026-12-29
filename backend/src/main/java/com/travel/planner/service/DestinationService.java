package com.travel.planner.service;

import com.travel.planner.dto.DestinationDetailVO;
import com.travel.planner.dto.DestinationDetailVO.DaySummaryVO;
import com.travel.planner.dto.DestinationDetailVO.LandmarkVO;
import com.travel.planner.dto.DestinationDetailVO.RouteTemplateSummaryVO;
import com.travel.planner.dto.DestinationHotVO;
import com.travel.planner.dto.TripPlan;
import com.travel.planner.dto.TripPlan.BudgetBreakdown;
import com.travel.planner.dto.TripPlan.DayPlan;
import com.travel.planner.dto.TripPlan.Item;
import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.repository.FavoriteRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CurrentUser;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 热门城市目的地与精选参考路线预设服务（支持关联当前用户的实时收藏状态与一键套用参考路线草案）。
 */
@Service
public class DestinationService {

    private record LandmarkPreset(
            String id,
            String name,
            String location,
            String imageUrl,
            double rating,
            String visitedCountText,
            String summary,
            List<String> tags,
            String category,
            double lng,
            double lat
    ) {
    }

    private record RoutePreset(
            String templateId,
            String title,
            String highlightTag,
            String highlightTone,
            List<DaySummaryVO> daysSummary,
            int days,
            String daysLabel,
            String audienceNote,
            int budgetPerPerson,
            String pace,
            TripPlan plan
    ) {
    }

    private record CityPreset(
            String cityCode,
            String name,
            String cardSubtitle,
            String headline,
            String subtitle,
            String tag,
            String region,
            String coverUrl,
            String bestSeason,
            String recommendedDays,
            int cardDays,
            int budgetPerPerson,
            List<LandmarkPreset> landmarks,
            List<RoutePreset> routes
    ) {
    }

    private final FavoriteRepository favoriteRepository;
    private final CurrentUser currentUser;
    private final AuthService authService;
    private final List<CityPreset> orderedCities;
    private final Map<String, CityPreset> byCode;
    private final Map<String, RoutePreset> byTemplateId;

    public DestinationService(FavoriteRepository favoriteRepository,
                              CurrentUser currentUser,
                              AuthService authService) {
        this.favoriteRepository = favoriteRepository;
        this.currentUser = currentUser;
        this.authService = authService;
        this.orderedCities = buildPresets();
        Map<String, CityPreset> cityMap = new LinkedHashMap<>();
        Map<String, RoutePreset> tplMap = new LinkedHashMap<>();
        for (CityPreset c : orderedCities) {
            cityMap.put(c.cityCode().toLowerCase(Locale.ROOT), c);
            for (RoutePreset r : c.routes()) {
                tplMap.put(r.templateId(), r);
            }
        }
        this.byCode = Map.copyOf(cityMap);
        this.byTemplateId = Map.copyOf(tplMap);
    }

    /** 首页「热门推荐」列表。 */
    public List<DestinationHotVO> listHotDestinations() {
        return orderedCities.stream()
                .map(c -> new DestinationHotVO(
                        c.cityCode(),
                        c.name(),
                        c.cardSubtitle(),
                        c.tag(),
                        c.region(),
                        c.coverUrl(),
                        c.recommendedDays(),
                        c.cardDays(),
                        c.budgetPerPerson()))
                .toList();
    }

    /** 获取指定城市完整详情，并关联当前登录用户的收藏状态。 */
    public DestinationDetailVO getCityDetail(String cityCode) {
        if (cityCode == null || cityCode.isBlank()) {
            throw new ResourceNotFoundException("未指定目的地城市");
        }
        CityPreset city = byCode.get(cityCode.trim().toLowerCase(Locale.ROOT));
        if (city == null) {
            throw new ResourceNotFoundException("未找到该目的地城市：" + cityCode);
        }

        List<FavoriteRepository.FavoriteRow> userFavs = List.of();
        Optional<String> username = currentUser.username();
        if (username.isPresent()) {
            try {
                long uid = authService.userId(username.get());
                userFavs = favoriteRepository.listByOwner(uid);
            } catch (Exception ignored) {
                userFavs = List.of();
            }
        }

        List<LandmarkVO> landmarks = new ArrayList<>();
        for (LandmarkPreset lm : city.landmarks()) {
            FavoriteRepository.FavoriteRow matched = findMatchedFavorite(userFavs, lm);
            landmarks.add(new LandmarkVO(
                    lm.id(),
                    lm.name(),
                    lm.location(),
                    lm.imageUrl(),
                    lm.rating(),
                    lm.visitedCountText(),
                    lm.summary(),
                    lm.tags(),
                    lm.category(),
                    lm.lng(),
                    lm.lat(),
                    matched != null,
                    matched == null ? null : matched.id()));
        }

        List<RouteTemplateSummaryVO> routes = city.routes().stream()
                .map(r -> new RouteTemplateSummaryVO(
                        r.templateId(),
                        r.title(),
                        r.highlightTag(),
                        r.highlightTone(),
                        r.daysSummary(),
                        r.days(),
                        r.daysLabel(),
                        r.audienceNote(),
                        r.budgetPerPerson(),
                        r.pace()))
                .toList();

        return new DestinationDetailVO(
                city.cityCode(),
                city.name(),
                city.headline(),
                city.subtitle(),
                city.tag(),
                city.coverUrl(),
                city.bestSeason(),
                city.recommendedDays(),
                city.budgetPerPerson(),
                landmarks,
                routes);
    }

    /** 查找参考路线模板对应的完整结构化行程（供工作台一键套用为草案）。 */
    public TripPlan findTemplatePlan(String templateId) {
        if (templateId == null || templateId.isBlank()) {
            throw new ResourceNotFoundException("未指定参考路线模板");
        }
        RoutePreset preset = byTemplateId.get(templateId.trim());
        if (preset == null) {
            throw new ResourceNotFoundException("参考路线不存在：" + templateId);
        }
        return TripService.ensureItemIds(TripService.recalculateBudget(preset.plan()));
    }

    private static FavoriteRepository.FavoriteRow findMatchedFavorite(List<FavoriteRepository.FavoriteRow> rows, LandmarkPreset lm) {
        if (rows == null || rows.isEmpty()) return null;
        for (FavoriteRepository.FavoriteRow row : rows) {
            if (row.name() != null && row.name().equals(lm.name())
                    && safe(row.location()).equals(safe(lm.location()))) {
                return row;
            }
        }
        for (FavoriteRepository.FavoriteRow row : rows) {
            if (row.name() != null && row.name().equals(lm.name())) {
                return row;
            }
        }
        return null;
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static String normalizeItemType(String raw) {
        if (raw == null) {
            return "景点";
        }
        return switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "sight", "attraction", "spot", "scenic", "landmark", "景点" -> "景点";
            case "food", "restaurant", "dining", "meal", "snack", "cafe", "餐饮", "美食" -> "餐饮";
            case "hotel", "stay", "accommodation", "lodging", "住宿", "酒店" -> "住宿";
            case "transport", "transit", "flight", "train", "bus", "transfer", "交通" -> "交通";
            case "shopping", "购物" -> "购物";
            case "activity", "experience", "entertainment", "体验", "活动" -> "体验";
            case "other", "其他" -> "其他";
            default -> raw.trim();
        };
    }

    private static Item item(String time, String type, String title, String desc, String loc,
                             double cost, String tip, double lng, double lat, int minutes) {
        return new Item(time, normalizeItemType(type), title, desc, loc, cost, tip, "generated", "精选路线模板",
                null, lng, lat, minutes);
    }

    private static List<CityPreset> buildPresets() {
        return List.of(
                buildHangzhou(),
                buildBeijing(),
                buildChengdu(),
                buildDali(),
                buildXian(),
                buildXiamen(),
                buildOsaka(),
                buildKyoto(),
                buildTokyo()
        );
    }

    private static CityPreset buildHangzhou() {
        List<LandmarkPreset> landmarks = List.of(
                new LandmarkPreset("hz-xihu", "西湖风景区", "浙江省杭州市西湖区龙井路1号", "img/dest-hangzhou.jpg",
                        4.9, "2.4万人去过", "世界文化遗产，断桥残雪、雷峰夕照与游船泛舟",
                        List.of("自然风光", "必打卡"), "自然风光", 120.1489, 30.2465),
                new LandmarkPreset("hz-lingyin", "灵隐寺", "浙江省杭州市西湖区法云弄1号", "img/spot-hz-lingyin.jpg",
                        4.8, "1.8万人去过", "千年古刹，飞来峰摩崖石窟，清幽礼佛与素斋",
                        List.of("历史人文", "祈福古刹"), "人文古迹", 120.1014, 30.2408),
                new LandmarkPreset("hz-xixi", "西溪湿地", "浙江省杭州市西湖区天目山路518号", "img/spot-hz-xixi.jpg",
                        4.7, "1.2万人去过", "国家级湿地公园，摇橹泛舟，水乡生态漫步",
                        List.of("自然生态", "游船慢行"), "自然风光", 120.0628, 30.2738),
                new LandmarkPreset("hz-longjing", "龙井村", "浙江省杭州市西湖区龙井路", "img/spot-hz-longjing.jpg",
                        4.7, "9.8千人去过", "西湖龙井核心产区，茶山漫步，农家品茗问茶",
                        List.of("茶乡文化", "休闲体验"), "自然风光", 120.1112, 30.2215),
                new LandmarkPreset("hz-hefang", "河坊街与南宋御街", "浙江省杭州市上城区河坊街180号", "img/dest-hangzhou.jpg",
                        4.6, "1.5万人去过", "南宋韵味历史街区，杭帮小吃、非遗手作与夜游打卡",
                        List.of("历史街区", "地道美食"), "特色美食", 120.1714, 30.2412)
        );

        TripPlan classic3d = new TripPlan(
                "杭州经典 3日慢游环线", "杭州", 3, "2人", 2000.0,
                "串联西湖湖景、灵隐禅意与龙井茶山，3天2晚节奏宽松舒适，兼顾江南山水与杭帮风味。",
                List.of(
                        new DayPlan(1, "湖山初见 · 断桥白堤至雷峰夕照", List.of(
                                item("09:00 - 11:30", "sight", "断桥残雪与白堤漫步", "从断桥出发沿白堤漫步至孤山，感受西湖开阔湖面与杨柳晨景。", "浙江省杭州市西湖区白堤", 0, "建议 9 点前抵达避开人流", 120.1516, 30.2587, 150),
                                item("12:00 - 13:30", "food", "楼外楼（孤山路店）", "品尝西湖醋鱼、龙井虾仁与东坡肉等经典杭帮菜。", "浙江省杭州市西湖区孤山路30号", 160, "提前排队或取号更省时", 120.1436, 30.2518, 90),
                                item("14:30 - 17:30", "sight", "苏堤春晓与雷峰塔夕照", "乘画舫登三潭印月后前往南屏晚钟，登雷峰塔看西湖落日。", "浙江省杭州市西湖区南山路15号", 95, "日落前 40 分钟上塔视野最佳", 120.1489, 30.2314, 180),
                                item("18:30 - 20:00", "food", "南山路湖畔晚餐", "沿南山路夜色散步并用晚餐，感受西湖夜晚灯光韵味。", "浙江省杭州市西湖区南山路", 120, "晚间沿湖微风较凉可备薄外套", 120.1538, 30.2369, 90)
                        )),
                        new DayPlan(2, "禅意清幽 · 飞来峰与灵隐寺祈福", List.of(
                                item("08:30 - 11:30", "sight", "飞来峰造像与灵隐寺", "赏五代至元代石窟造像，入千年古刹灵隐寺清幽礼佛。", "浙江省杭州市西湖区法云弄1号", 75, "景区门票含飞来峰与香花券两段", 120.1014, 30.2408, 180),
                                item("12:00 - 13:30", "food", "十方苑素斋", "品尝灵隐寺招牌素面与清新时蔬菌菇素菜。", "浙江省杭州市西湖区灵隐寺内", 55, "素面清淡鲜美，分量充足", 120.1018, 30.2412, 90),
                                item("14:30 - 17:00", "sight", "上天竺法喜寺与茅家埠", "探访幽静法喜讲寺，随后沿杨公堤至茅家埠赏野趣湿地。", "浙江省杭州市西湖区天竺路338号", 10, "法喜寺御守文创馆位于山门右侧", 120.0956, 30.2279, 150)
                        )),
                        new DayPlan(3, "茶香宋韵 · 龙井九溪与河坊街", List.of(
                                item("09:00 - 11:30", "sight", "龙井村茶山与九溪烟树", "穿梭万亩龙井茶园小径，经十里琅珰下九溪看溪涧绿荫。", "浙江省杭州市西湖区龙井路", 0, "穿防滑平底鞋走石板林荫路更舒适", 120.1112, 30.2215, 150),
                                item("12:00 - 13:30", "food", "茶村农家问茶午宴", "伴着茶香享用竹笋老鸭煲、茶香鸡与时鲜山野菜。", "浙江省杭州市西湖区龙井村", 110, "可顺便了解头春龙井冲泡水温", 120.1105, 30.2210, 90),
                                item("14:30 - 17:30", "sight", "河坊街与南宋御街", "逛百年老字号、品葱包烩定胜糕，轻松挑选伴手礼返程。", "浙江省杭州市上城区河坊街180号", 80, "避开正街高价特产，御街侧巷更有老味道", 120.1714, 30.2412, 180)
                        ))
                ),
                new BudgetBreakdown(900.0, 520.0, 260.0, 180.0, 140.0),
                List.of("西湖景区周末易拥堵，建议地铁 1 号线龙翔桥站下车步行入湖区", "灵隐寺建议上午 8:30 前入园，光线与游览体验最佳"),
                false, List.of(), null, 2000.0, true, "休闲", List.of("自然风光", "历史人文", "地道美食")
        );

        TripPlan family2d = new TripPlan(
                "杭州亲子 2日休闲逛吃", "杭州", 2, "2大1小", 1500.0,
                "专为亲子家庭设计的省力 2日方案，游船、动物园、摇橹船与温和口味杭帮菜兼顾，步数友好。",
                List.of(
                        new DayPlan(1, "湖光泛舟 · 西湖游船与湖滨夜景", List.of(
                                item("09:30 - 11:30", "sight", "西湖游船登三潭印月", "湖滨一公园码头乘大画舫登岛打卡一元纸币同款实景。", "浙江省杭州市西湖区湖滨路", 70, "画舫平稳宽敞，适合推婴儿车", 120.1592, 30.2528, 120),
                                item("12:00 - 13:30", "food", "湖滨杭帮家常菜", "点片儿川、响铃卷与蜜汁藕，少辣清甜更适合小朋友。", "浙江省杭州市上城区东坡路", 120, "可提前线上取号减少等位", 120.1620, 30.2535, 90),
                                item("14:30 - 17:00", "sight", "柳浪闻莺大草坪休闲", "沿平缓湖岸树荫骑行散步，在草坪喂鸽子与野餐休息。", "浙江省杭州市上城区南山路87号", 0, "傍晚湖滨音乐喷泉适合全家同赏", 120.1558, 30.2403, 150)
                        )),
                        new DayPlan(2, "水乡探秘 · 西溪湿地与萌宠互动", List.of(
                                item("09:30 - 12:00", "sight", "西溪湿地摇橹船体验", "乘坐慢悠悠传统摇橹船穿行芦苇水道，寻水鸟看鱼鹰。", "浙江省杭州市西湖区天目山路518号", 140, "周家村主入口乘船路线最经典", 120.0628, 30.2738, 150),
                                item("12:30 - 14:00", "food", "慢生活街区简餐", "湿地河渚街内选用农家套餐与鲜榨果饮，就餐安静便捷。", "浙江省杭州市西湖区西溪湿地河渚街", 90, "河渚塔可免费登高俯瞰水网", 120.0725, 30.2704, 90),
                                item("14:30 - 17:00", "sight", "杭州动物园看大熊猫", "虎跑路林荫小道轻松逛园，看大熊猫馆与长颈鹿馆。", "浙江省杭州市西湖区虎跑路40号", 40, "园内坡道平缓且配有接驳观光车", 120.1355, 30.2141, 150)
                        ))
                ),
                new BudgetBreakdown(520.0, 420.0, 180.0, 250.0, 130.0),
                List.of("亲子出行建议携轻便折叠推车与驱蚊湿巾", "西溪湿地摇橹船按小时计费，建议上午入园光线柔和不晒"),
                false, List.of(), null, 1500.0, true, "休闲", List.of("亲子游乐", "自然风光")
        );

        return new CityPreset(
                "hangzhou", "杭州", "江南水韵 · 3-4天",
                "杭州 · 西湖山水与江南诗意", "漫步西湖十景，寻古刹静谧，品龙井茶香",
                "自然风光", "国内", "img/dest-hangzhou.jpg", "3-5月 / 9-11月", "3-4天", 3, 2200,
                landmarks,
                List.of(
                        new RoutePreset("tpl-hz-classic-3d", "经典 3日慢游环线", "85% 游客首选·经典慢游", "accent",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "断桥残雪 → 白堤漫步 → 雷峰塔夕照 → 湖畔晚餐"),
                                        new DaySummaryVO(2, "Day 2", "飞来峰 → 灵隐寺 → 天竺禅意 → 法喜寺祈福"),
                                        new DaySummaryVO(3, "Day 3", "龙井村问茶 → 九溪烟树 → 河坊街老街体验")
                                ),
                                3, "3天2晚", "适合首次游玩", 2000, "轻松慢游", classic3d),
                        new RoutePreset("tpl-hz-family-2d", "亲子 2日休闲逛吃", "亲子度假·舒适省力", "warm",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "西湖游船登岛 → 柳浪闻莺草坪 → 湖滨银泰夜景"),
                                        new DaySummaryVO(2, "Day 2", "西溪湿地摇橹船 → 杭州动物园 → 品地道杭帮菜")
                                ),
                                2, "2天1晚", "步数少轻松", 1500, "轻松慢游", family2d)
                )
        );
    }

    private static CityPreset buildBeijing() {
        List<LandmarkPreset> landmarks = List.of(
                new LandmarkPreset("bj-gugong", "故宫博物院", "北京市东城区景山前街4号", "img/dest-beijing.jpg",
                        4.9, "3.6万人去过", "明清两代皇家宫殿建筑群，红墙黄瓦中轴线核心地标",
                        List.of("历史人文", "必打卡"), "人文古迹", 116.3970, 39.9180),
                new LandmarkPreset("bj-greatwall", "八达岭长城", "北京市延庆区G6京藏高速58号出口", "img/dest-beijing.jpg",
                        4.8, "2.9万人去过", "万里长城最具代表性段落，北八楼俯瞰雄关山势",
                        List.of("世界遗产", "壮丽山川"), "人文古迹", 116.0169, 40.3598),
                new LandmarkPreset("bj-yiheyuan", "颐和园", "北京市海淀区新建宫门路19号", "img/dest-hangzhou.jpg",
                        4.8, "2.1万人去过", "集皇家园林山水精华于一体，昆明湖长廊与十七孔桥",
                        List.of("皇家园林", "自然风光"), "自然风光", 116.2755, 39.9999),
                new LandmarkPreset("bj-tiantan", "天坛公园", "北京市东城区天坛东里甲1号", "img/dest-beijing.jpg",
                        4.8, "1.9万人去过", "明清帝王祭天圣地，祈年殿三重檐蓝瓦庄重对称",
                        List.of("古建美学", "文化漫步"), "人文古迹", 116.4108, 39.8822),
                new LandmarkPreset("bj-shichahai", "什刹海与南锣鼓巷", "北京市西城区前海西街", "img/dest-xian.jpg",
                        4.6, "2.2万人去过", "京味胡同四合院与银锭桥水岸暮色，老北京茶馆小吃云集",
                        List.of("京味胡同", "地道美食"), "休闲娱乐", 116.3886, 39.9403)
        );

        TripPlan classic4d = new TripPlan(
                "北京经典 4日中轴文化线", "北京", 4, "2人", 2800.0,
                "涵盖故宫、天坛、八达岭长城与颐和园四大世界遗产，配合前门与什刹海胡同美食，经典不走回头路。",
                List.of(
                        new DayPlan(1, "中轴皇家韵 · 天安门广场与故宫景山", List.of(
                                item("08:30 - 12:30", "sight", "故宫博物院", "经午门入太和殿、乾清宫、御花园，神武门出宫。", "北京市东城区景山前街4号", 60, "提前 7 天 20:00 实名预约门票", 116.3970, 39.9180, 240),
                                item("13:00 - 14:30", "food", "四季民福烤鸭（故宫店）", "享现片酥香北京烤鸭与炸酱面，窗位可望东华门护城河。", "北京市东城区南池子大街11号", 160, "游览御花园后提前线上取号", 116.4046, 39.9154, 90),
                                item("15:00 - 17:30", "sight", "景山公园万春亭与前门大街", "登万春亭俯瞰故宫金色屋顶全景，晚逛前门大街。", "北京市西城区景山西街44号", 2, "下午四点光影斜照紫禁城最佳", 116.3968, 39.9261, 150)
                        )),
                        new DayPlan(2, "天人合一 · 天坛与胡同夜市", List.of(
                                item("09:00 - 11:30", "sight", "天坛公园", "南门进依次游览圜丘、回音壁、丹陛桥与祈年殿。", "北京市东城区天坛东里甲1号", 34, "建议购联票才能进祈年殿与回音壁内坛", 116.4108, 39.8822, 150),
                                item("12:30 - 14:00", "food", "南门涮肉", "传统景泰蓝铜锅清水涮手切鲜羊肉配老北京麻酱。", "北京市东城区永内东街东里", 130, "麻酱配韭菜花腐乳最正宗", 116.4105, 39.8745, 90),
                                item("15:30 - 18:30", "sight", "什刹海与烟袋斜街", "沿前海后海漫步银锭桥，穿胡同听京味故事与听曲儿。", "北京市西城区什刹海", 0, "黄昏时分银锭观山最出片", 116.3886, 39.9403, 180)
                        )),
                        new DayPlan(3, "雄关漫道 · 八达岭长城与奥园夜景", List.of(
                                item("08:00 - 12:30", "sight", "八达岭长城", "清河站乘京张高铁 25 分钟直达，攀北一楼至北八楼好汉坡。", "北京市延庆区八达岭长城", 140, "穿防风防滑鞋，北段体力适中可搭索道", 116.0169, 40.3598, 240),
                                item("15:00 - 18:30", "sight", "奥林匹克公园鸟巢水立方", "下午返城休整后看鸟巢、冰丝带与水立方华灯夜景。", "北京市朝阳区国家体育场南路1号", 0, "夜景亮灯时间约 19:00 左右", 116.3965, 39.9929, 180)
                        )),
                        new DayPlan(4, "皇家园林 · 颐和园与圆明园", List.of(
                                item("09:00 - 12:30", "sight", "颐和园", "东宫门入园游仁寿殿、长廊、佛香阁与十七孔桥。", "北京市海淀区新建宫门路19号", 60, "昆明湖可乘游船直抵南湖岛", 116.2755, 39.9999, 210),
                                item("13:00 - 14:30", "food", "颐和园周边京味私房菜", "尝豌豆黄、艾窝窝与老北京炙子烤肉。", "北京市海淀区西苑商圈", 110, "午后交通便利直通地铁 4 号线", 116.2912, 39.9985, 90)
                        ))
                ),
                new BudgetBreakdown(1280.0, 680.0, 360.0, 320.0, 160.0),
                List.of("故宫周一闭馆、需提前 7 天实名抢票", "去八达岭建议提前买好清河站往返高铁票"),
                false, List.of(), null, 2800.0, true, "适中", List.of("历史人文", "拍照打卡")
        );

        TripPlan hutong2d = new TripPlan(
                "北京周末 2日胡同艺术行", "北京", 2, "2人", 1600.0,
                "适合周末轻度假的两日都市漫步，聚焦五道营胡同、798艺术区与京城古韵。",
                List.of(
                        new DayPlan(1, "京味慢巷 · 雍和宫与五道营胡同", List.of(
                                item("09:30 - 11:30", "sight", "雍和宫与国子监街", "感受红墙古刹檀香与国子监百年牌楼槐荫。", "北京市东城区雍和宫大街12号", 25, "香灰手串馆在雍和宫内中轴两侧", 116.4173, 39.9472, 120),
                                item("12:00 - 13:30", "food", "五道营胡同特色小馆", "探访胡同独立咖啡馆与融合京菜露台。", "北京市东城区五道营胡同", 110, "胡同内步行惬意，拍照文艺", 116.4135, 39.9498, 90),
                                item("14:30 - 17:30", "sight", "景山与北海公园白塔", "划船过北海白塔倒影，傍晚吹晚风听民谣。", "北京市西城区文津街1号", 20, "琼华岛南岸白塔视角极佳", 116.3894, 39.9277, 180)
                        )),
                        new DayPlan(2, "现代先锋 · 798 艺术区与亮马河", List.of(
                                item("10:00 - 13:00", "sight", "798 艺术区看展", "老工业红砖厂房改造的画廊群、买手店与涂鸦墙。", "北京市朝阳区酒仙桥路4号", 60, "部分独立展览免费开放，周一较多场馆闭馆", 116.4956, 39.9840, 180),
                                item("14:00 - 16:30", "sight", "亮马河国际风情水岸", "顺河岸栈道漫步小酌咖啡，体验京城松弛夜生活序曲。", "北京市朝阳区燕莎桥东", 80, "沿河绿道平坦好走", 116.4628, 39.9492, 150)
                        ))
                ),
                new BudgetBreakdown(720.0, 480.0, 160.0, 110.0, 130.0),
                List.of("北京地铁网络极其发达，全程绿色公交地铁最快"),
                false, List.of(), null, 1600.0, true, "休闲", List.of("历史人文", "地道美食", "拍照打卡")
        );

        return new CityPreset(
                "beijing", "北京", "古都中轴 · 4天",
                "北京 · 千年古都与京味烟火", "仰望紫禁红墙与万里长城，穿行老北京胡同烟火",
                "历史人文", "国内", "img/dest-beijing.jpg", "4-5月 / 9-10月", "4-5天", 4, 2800,
                landmarks,
                List.of(
                        new RoutePreset("tpl-bj-classic-4d", "中轴文化 4日经典线", "82% 首次来京必选", "accent",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "故宫博物院 → 景山万春亭 → 前门烤鸭"),
                                        new DaySummaryVO(2, "Day 2", "天坛祈年殿 → 南门铜锅涮肉 → 什刹海暮色"),
                                        new DaySummaryVO(3, "Day 3", "八达岭长城 → 鸟巢水立方夜景 → 颐和园")
                                ),
                                4, "4天3晚", "首次必游全覆盖", 2800, "标准舒适", classic4d),
                        new RoutePreset("tpl-bj-hutong-2d", "胡同艺术 2日轻漫游", "周末 Citywalk 推荐", "warm",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "雍和宫 → 国子监街 → 五道营胡同 → 北海白塔"),
                                        new DaySummaryVO(2, "Day 2", "798 艺术区看展 → 亮马河畔下午茶")
                                ),
                                2, "2天1晚", "年轻文艺轻出行", 1600, "轻松慢游", hutong2d)
                )
        );
    }

    private static CityPreset buildChengdu() {
        List<LandmarkPreset> landmarks = List.of(
                new LandmarkPreset("cd-panda", "成都大熊猫繁育研究基地", "四川省成都市成华区熊猫大道1375号", "img/dest-chengdu.jpg",
                        4.9, "2.8万人去过", "世界知名大熊猫保护基地，晨间看滚滚啃竹子打盹",
                        List.of("亲子必去", "国宝萌宠"), "自然风光", 104.1456, 30.7336),
                new LandmarkPreset("cd-kuanzhai", "宽窄巷子", "四川省成都市青羊区金河路口", "img/dest-chengdu.jpg",
                        4.6, "2.3万人去过", "清代老川西四合院群落，宽巷慢生活、窄巷品味文艺茶室",
                        List.of("老城风貌", "逛吃街区"), "休闲娱乐", 104.0533, 30.6634),
                new LandmarkPreset("cd-jinli", "武侯祠与锦里古街", "四川省成都市武侯区武侯祠大街231号", "img/dest-xian.jpg",
                        4.8, "2.0万人去过", "红墙竹影三国圣地与川西民俗夜市，红灯笼水岸夜韵十足",
                        List.of("三国文化", "古风夜市"), "人文古迹", 104.0487, 30.6468),
                new LandmarkPreset("cd-dujiangyan", "都江堰景区", "四川省成都市都江堰市公园路", "img/spot-hz-xixi.jpg",
                        4.9, "1.6万人去过", "两千余年无坝引水奇迹，玉垒阁、鱼嘴分水堤与南桥蓝眼泪",
                        List.of("世界遗产", "山水工程"), "人文古迹", 103.6152, 31.0017),
                new LandmarkPreset("cd-yulin", "玉林路与人民公园", "四川省成都市青羊区少城路12号", "img/dest-chengdu.jpg",
                        4.7, "1.7万人去过", "鹤鸣茶社竹椅盖碗茶、小酒馆夜色与地道串串冒菜一条街",
                        List.of("慢生活", "地道美食"), "特色美食", 104.0575, 30.6584)
        );

        TripPlan panda4d = new TripPlan(
                "成都熊猫美食 4日安逸行", "成都", 4, "2人", 2100.0,
                "上午看国宝滚滚与千年水利奇迹都江堰，下午老茶馆竹椅采耳，晚上火锅冷锅串串吃到爽。",
                List.of(
                        new DayPlan(1, "老城烟火 · 人民公园盖碗茶与宽窄巷子", List.of(
                                item("10:00 - 12:30", "sight", "人民公园鹤鸣茶社", "体验百年老茶馆竹椅坝坝茶，慢慢喝三花茶享受巴适慢时光。", "四川省成都市青羊区少城路12号", 45, "上午九点半十点阳光斜洒银杏最出片", 104.0575, 30.6584, 150),
                                item("13:00 - 14:30", "food", "宽窄巷子与奎星楼街川菜", "打卡冒烤鸭、钟水饺、甜水面和蛋烘糕。", "四川省成都市青羊区奎星楼街", 95, "奎星楼街本地餐馆性价比高不踩雷", 104.0566, 30.6657, 90),
                                item("16:30 - 20:00", "sight", "武侯祠红墙竹影与锦里夜游", "走武侯祠红墙夹道，夜幕亮灯后在锦里逛皮影与小吃。", "四川省成都市武侯区武侯祠大街231号", 50, "红墙竹影适合下午四点半光线", 104.0487, 30.6468, 180)
                        )),
                        new DayPlan(2, "萌宠清晨 · 大熊猫基地与东郊记忆", List.of(
                                item("07:45 - 11:30", "sight", "成都大熊猫繁育研究基地", "早入园直接坐观光车到太阳产房、月亮产房与花花馆。", "四川省成都市成华区熊猫大道1375号", 55, "大熊猫早上 8-10 点最活跃，中午多睡觉", 104.1456, 30.7336, 210),
                                item("12:30 - 14:00", "food", "建设路小吃街", "吃烤猪蹄、锅巴土豆、叶婆婆钵钵鸡等成都热门小吃。", "四川省成都市成华区建设巷", 75, "错峰避开 18 点后超长排队", 104.1047, 30.6725, 90),
                                item("15:00 - 18:00", "sight", "东郊记忆与太古里", "逛工业风文创园“成都”巨型汉字墙，晚上太古里看裸眼3D大屏。", "四川省成都市成华区建设南支路4号", 0, "太古里大慈寺闹中取静值得顺道参观", 104.1228, 30.6682, 180)
                        )),
                        new DayPlan(3, "拜水问山 · 都江堰一日往返", List.of(
                                item("08:30 - 12:30", "sight", "都江堰水利工程", "犀牛浦快铁 30 分钟抵达离堆公园，游飞沙堰、鱼嘴与安澜索桥。", "四川省成都市都江堰市公园路", 80, "推荐逆行“秦堰楼进—离堆出”下坡轻松", 103.6152, 31.0017, 240),
                                item("13:00 - 14:30", "food", "灌县古城葱葱卷与豆花面", "体验传统街巷手工甜豆花、钟鸭子等本地老字号。", "四川省成都市都江堰市幸福路", 65, "傍晚可在南桥看岷江激流灯光水色", 103.6177, 30.9964, 90)
                        )),
                        new DayPlan(4, "文艺扫货 · 杜甫草堂与玉林小酒馆", List.of(
                                item("09:30 - 12:00", "sight", "杜甫草堂博物馆", "翠竹掩映诗圣茅屋，林荫溪流极富文雅气质。", "四川省成都市青羊区青华路37号", 50, "推荐请人工讲解或租智能导览", 104.0294, 30.6601, 150),
                                item("13:00 - 16:30", "food", "玉林菜市与小酒馆社区漫步", "在老社区买现烤椒盐锅盔、手提兔头与冰粉作为完美收尾。", "四川省成都市武侯区玉林西路", 95, "菜市场周边地道小吃琳琅满目", 104.0631, 30.6307, 180)
                        ))
                ),
                new BudgetBreakdown(950.0, 560.0, 260.0, 240.0, 90.0),
                List.of("熊猫基地与三星堆/都江堰快铁票建议提前 2 天预订", "肠胃较敏感可请餐馆牛油火锅点微辣或鸳鸯锅"),
                false, List.of(), null, 2100.0, true, "休闲", List.of("地道美食", "自然风光", "历史人文")
        );

        TripPlan food2d = new TripPlan(
                "成都 2日街头美味寻味线", "成都", 2, "2人", 1300.0,
                "两天纯享成都烟火与慢生活，上午滚滚吸猫，下午老茶馆采耳，从清晨担担面吃到夜宵串串。",
                List.of(
                        new DayPlan(1, "国宝晨光 + 老巷饕餮", List.of(
                                item("08:00 - 11:30", "sight", "成都大熊猫基地清晨游", "打卡萌兰花花同款园区，拍林下啃笋萌态。", "四川省成都市成华区熊猫大道1375号", 55, "早 8 点前入园几乎不排队", 104.1456, 30.7336, 210),
                                item("12:30 - 14:30", "food", "文殊院严太婆锅盔与洞子口张老二凉粉", "脆香牛肉锅盔配甜水面，百年古刹红墙拍照。", "四川省成都市青羊区文殊院街", 50, "文殊院可免费领三支清香", 104.0725, 30.6746, 120),
                                item("17:30 - 20:30", "food", "玉林路牛油火锅与冰粉夜宵", "沉浸式体验老成都晚饭文化，手搓红糖糍粑解辣。", "四川省成都市武侯区玉林南路", 140, "搭配唯怡豆奶最本地", 104.0642, 30.6295, 180)
                        )),
                        new DayPlan(2, "锦官城慢调 + 滨江晚风", List.of(
                                item("10:00 - 12:30", "sight", "望江楼公园竹海漫步", "在百余种翠竹清幽小径间感受薛涛井川西诗意。", "四川省成都市武侯区望江路30号", 20, "外园开放免费，核心古迹区小巧清雅", 104.0908, 30.6317, 150),
                                item("14:00 - 17:00", "sight", "安顺廊桥与锦江游船", "下午喝盖碗茶休整，日落时分看廊桥水幕流光。", "四川省成都市锦江区滨江东路", 90, "岸边音乐清吧氛围轻松不喧闹", 104.0882, 30.6462, 180)
                        ))
                ),
                new BudgetBreakdown(480.0, 460.0, 140.0, 120.0, 100.0),
                List.of("周末玉林火锅店 18:00 后容易等位，建议提前线上取号"),
                false, List.of(), null, 1300.0, true, "休闲", List.of("地道美食", "拍照打卡")
        );

        return new CityPreset(
                "chengdu", "成都", "安逸烟火 · 4天",
                "成都 · 国宝萌趣与巴适慢生活", "清晨看大熊猫啃竹，午后老茶馆晒太阳，夜晚火锅串串正当时",
                "美食休闲", "国内", "img/dest-chengdu.jpg", "3-6月 / 9-11月", "3-4天", 4, 2100,
                landmarks,
                List.of(
                        new RoutePreset("tpl-cd-panda-4d", "熊猫美食 4日安逸线", "88% 吃货家庭首选", "accent",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "鹤鸣茶社喝茶 → 宽窄奎星楼美食 → 锦里夜游"),
                                        new DaySummaryVO(2, "Day 2", "熊猫基地清晨看花花 → 建设路小吃 → 太古里"),
                                        new DaySummaryVO(3, "Day 3", "都江堰水利工程 → 南桥水色 → 杜甫草堂")
                                ),
                                4, "4天3晚", "轻松吃喝不赶路", 2100, "轻松慢游", panda4d),
                        new RoutePreset("tpl-cd-food-2d", "街头寻味 2日慢享游", "周末说走就走", "warm",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "大熊猫基地 → 文殊院甜水面锅盔 → 玉林火锅"),
                                        new DaySummaryVO(2, "Day 2", "望江楼公园品茗 → 安顺廊桥锦江晚风")
                                ),
                                2, "2天1晚", "纯正吃货微度假", 1300, "轻松慢游", food2d)
                )
        );
    }

    private static CityPreset buildDali() {
        List<LandmarkPreset> landmarks = List.of(
                new LandmarkPreset("dl-erhai", "洱海生态廊道", "云南省大理白族自治州大理市环海西路", "img/dest-dali.jpg",
                        4.9, "2.5万人去过", "全长百余公里无机动车亲水步道，骑行看海鸥吹苍山风",
                        List.of("自然风光", "必打卡"), "自然风光", 100.1815, 25.7368),
                new LandmarkPreset("dl-gucheng", "大理古城", "云南省大理白族自治州大理市一塔路42号", "img/dest-dali.jpg",
                        4.7, "2.2万人去过", "南诏古韵石板街与白族扎染小巷，夜风民谣酒馆林立",
                        List.of("历史人文", "夜市逛吃"), "人文古迹", 100.1620, 25.6967),
                new LandmarkPreset("dl-santa", "崇圣寺三塔", "云南省大理白族自治州大理市三塔路", "img/spot-hz-lingyin.jpg",
                        4.8, "1.4万人去过", "南诏大理国千年地标，三塔倒影映衬苍山雪顶",
                        List.of("历史地标", "摄影机位"), "人文古迹", 100.1469, 25.7102),
                new LandmarkPreset("dl-xizhou", "喜洲古镇", "云南省大理白族自治州大理市喜洲镇", "img/spot-hz-longjing.jpg",
                        4.8, "1.7万人去过", "喜洲麦田四季流光、转角楼白族建筑群与现烤破酥粑粑",
                        List.of("田园稻浪", "非遗体验"), "自然风光", 100.1325, 25.8554),
                new LandmarkPreset("dl-shuanglang", "双廊古镇与南诏风情岛", "云南省大理白族自治州大理市双廊镇", "img/dest-dali.jpg",
                        4.7, "1.5万人去过", "洱海东岸海景咖啡露台，坐看苍山十九峰倒映碧水",
                        List.of("海景度假", "日落绝美"), "自然风光", 100.1945, 25.9102)
        );

        TripPlan erhai3d = new TripPlan(
                "大理环洱海 3日风花雪月", "大理", 3, "2人", 2300.0,
                "沿着苍山洱海划出经典半圆：海西骑行、喜洲麦田、周城扎染与双廊日落，感受西南松弛诗意。",
                List.of(
                        new DayPlan(1, "苍山洱水 · 龙龛码头日出与洱海廊道", List.of(
                                item("07:30 - 11:00", "sight", "龙龛码头日出与洱海生态廊道骑行", "清晨在水杉林木栈道看洱海日出，租电助力自行车沿湖西慢慢骑至才村。", "云南省大理市龙龛码头", 30, "海西紫外线较强注意物理防晒", 100.1912, 25.7204, 180),
                                item("12:00 - 13:30", "food", "白族酸辣鱼与乳扇小馆", "品尝洱海特色砂锅鱼、凉鸡米线配玫瑰鲜烤乳扇。", "云南省大理市大理古城人民路", 95, "人民路与红龙井多静谧小院餐厅", 100.1636, 25.6960, 90),
                                item("15:00 - 18:30", "sight", "崇圣寺三塔与大理古城漫步", "远观苍山背影下的唐宋三塔，傍晚入南门逛五华楼听街角民谣。", "云南省大理市大理古城", 75, "三塔倒影公园在东侧湖面机位最稳", 100.1469, 25.7102, 180)
                        )),
                        new DayPlan(2, "田园非遗 · 喜洲麦田与周城白族扎染", List.of(
                                item("09:30 - 12:30", "sight", "喜洲古镇与严家大院", "打卡转角楼与青绿/金黄稻田，学画一幅蓝白非遗扎染布。", "云南省大理市喜洲镇", 68, "正义门外大片稻田咖啡屋视野超好", 100.1325, 25.8554, 180),
                                item("13:00 - 14:30", "food", "喜洲现烤破酥粑粑与冰稀豆粉", "甜玫瑰糖与咸葱肉各来半块，清甜外酥里嫩。", "云南省大理市喜洲四方街", 35, "趁热吃最香脆", 100.1319, 25.8558, 90),
                                item("15:30 - 18:30", "sight", "双廊古镇与鹿卧山日落", "前往海东双廊选一家临海露台喝手冲云南小粒咖啡看日落。", "云南省大理市双廊镇", 80, "海东日落比海西更正对苍山余晖", 100.1945, 25.9102, 180)
                        )),
                        new DayPlan(3, "林间登高 · 苍山洗马潭与沙溪前奏", List.of(
                                item("09:00 - 13:00", "sight", "苍山感通索道与玉带云游路", "乘索道入林间听清碧溪水声，平缓栈道俯瞰整片洱海盆地。", "云南省大理市苍山感通景区", 110, "高海拔温度较低，上山穿冲锋衣", 100.1310, 25.6762, 210),
                                item("14:00 - 16:30", "food", "野生菌土鸡火锅收尾", "享松茸鸡油菌鲜汤火锅，搭配水性杨花蔬菜。", "云南省大理市下关商圈", 120, "菌类火锅一定要严格煮够计时再喝汤", 100.2280, 25.6064, 150)
                        ))
                ),
                new BudgetBreakdown(1050.0, 520.0, 320.0, 280.0, 130.0),
                List.of("高原云朵晴雨瞬变且紫外线强，墨镜、SPF50防晒与薄外套必备", "环洱海生态廊道内部仅允许扫码共享单车/电瓶观光车"),
                false, List.of(), null, 2300.0, true, "休闲", List.of("自然风光", "拍照打卡", "户外徒步")
        );

        TripPlan slow2d = new TripPlan(
                "大理海边发呆 2日慢假期", "大理", 2, "2人", 1450.0,
                "完全拒绝早起赶景点，两天时间全给苍山海景民宿、喜洲午后稻浪和古城晚风。",
                List.of(
                        new DayPlan(1, "海西漫游 · 生态廊道与才村下午茶", List.of(
                                item("10:00 - 12:30", "sight", "才村码头至廊道 S 弯", "租一辆复古双人自行车，随时停在无名水湾吹海风发呆。", "云南省大理市才村码头", 25, "避开正午暴晒，上午十点湖水正蓝", 100.1795, 25.7380, 150),
                                item("13:00 - 14:30", "food", "苍山脚下云南过桥米线", "选现切黑松露鲜汤米线与新鲜茉莉花鸡蛋饼。", "云南省大理市三月街周边", 65, "餐后顺逛古城北门菜市吃水果", 100.1560, 25.7022, 90),
                                item("16:00 - 19:30", "sight", "古城北门文创集市", "傍晚看白族匠人摊位，选一条手绘帆布包与鲜花饼礼盒。", "云南省大理市古城复兴路", 70, "夜风清凉宜人", 100.1620, 25.6967, 180)
                        )),
                        new DayPlan(2, "田野与海东日落 · 喜洲 + 双廊", List.of(
                                item("10:30 - 13:30", "sight", "喜洲田园手冲咖啡", "坐在麦田边木屋喝冰美式，看云影慢慢掠过苍山。", "云南省大理市喜洲镇", 60, "适合慢拍胶片风写真", 100.1325, 25.8554, 180),
                                item("15:00 - 18:30", "sight", "双廊海街日落", "沿着民族文化街水岸看渔船归港与苍山金色暮光。", "云南省大理市双廊镇", 40, "结束直接从大理站乘晚班动车返回", 100.1945, 25.9102, 180)
                        ))
                ),
                new BudgetBreakdown(680.0, 390.0, 220.0, 50.0, 110.0),
                List.of("洱海风大，长裙+披肩既防风又上镜"),
                false, List.of(), null, 1450.0, true, "休闲", List.of("自然风光", "地道美食", "拍照打卡")
        );

        return new CityPreset(
                "dali", "大理", "苍山洱海 · 3天",
                "大理 · 苍山暮雪与洱海清风", "环海骑行看日出鸥影，在喜洲麦田与白族小院里把时间放慢",
                "自然风光", "国内", "img/dest-dali.jpg", "3-5月 / 10-12月", "3-4天", 3, 2300,
                landmarks,
                List.of(
                        new RoutePreset("tpl-dl-erhai-3d", "风花雪月 3日环海线", "86% 情侣与自由行首选", "accent",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "龙龛日出 → 洱海廊道骑行 → 崇圣寺三塔"),
                                        new DaySummaryVO(2, "Day 2", "喜洲古镇麦田 → 白族扎染 → 双廊日落"),
                                        new DaySummaryVO(3, "Day 3", "苍山感通索道 → 玉带云游路 → 菌菇火锅")
                                ),
                                3, "3天2晚", "山海与田园兼顾", 2300, "轻松慢游", erhai3d),
                        new RoutePreset("tpl-dl-slow-2d", "发呆看海 2日松弛游", "不早起不赶场", "warm",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "才村 S 弯骑行 → 苍山米线 → 古城夜市"),
                                        new DaySummaryVO(2, "Day 2", "喜洲稻田咖啡 → 双廊海东夕阳")
                                ),
                                2, "2天1晚", "极致慢节奏疗愈", 1450, "轻松慢游", slow2d)
                )
        );
    }

    private static CityPreset buildXian() {
        List<LandmarkPreset> landmarks = List.of(
                new LandmarkPreset("xa-bingmayong", "秦始皇帝陵博物院", "陕西省西安市临潼区秦陵北路", "img/dest-xian.jpg",
                        4.9, "3.2万人去过", "世界第八大奇迹，震撼千人千面秦俑军阵与铜车马展厅",
                        List.of("世界奇迹", "必打卡"), "人文古迹", 109.2784, 34.3841),
                new LandmarkPreset("xa-datang", "大雁塔与大唐不夜城", "陕西省西安市雁塔区慈恩路46号", "img/dest-xian.jpg",
                        4.8, "2.7万人去过", "玄奘藏经玄都与盛唐灯火长街，夜赏长安鼓乐水舞",
                        List.of("盛唐夜色", "历史地标"), "人文古迹", 108.9642, 34.2194),
                new LandmarkPreset("xa-chengqiang", "西安城墙", "陕西省西安市碑林区南大街2号", "img/dest-beijing.jpg",
                        4.8, "2.1万人去过", "中国现存最完整古代城垣，永宁门日落环城骑行十三公里",
                        List.of("古建骑行", "日落绝佳"), "人文古迹", 108.9472, 34.2528),
                new LandmarkPreset("xa-shanbo", "陕西历史博物馆", "陕西省西安市雁塔区小寨东路91号", "img/dest-xian.jpg",
                        4.9, "2.4万人去过", "中华文明宝库缩影，何家村窖藏镶金兽首玛瑙杯真迹馆",
                        List.of("国宝云集", "文化深潜"), "人文古迹", 108.9547, 34.2241),
                new LandmarkPreset("xa-huimin", "洒金桥与回民街", "陕西省西安市莲湖区西羊市", "img/dest-chengdu.jpg",
                        4.7, "2.0万人去过", "碳水天堂：油泼面、肉夹馍、甑糕、牛羊肉泡馍齐聚",
                        List.of("碳水之都", "市井老味"), "特色美食", 108.9436, 34.2640)
        );

        TripPlan history3d = new TripPlan(
                "西安盛唐 3日历史探源线", "西安", 3, "2人", 1900.0,
                "串联秦始皇兵马俑、陕历博珍宝、永宁门城墙骑行与大唐不夜城盛景，沉浸穿越周秦汉唐。",
                List.of(
                        new DayPlan(1, "周秦威仪 · 兵马俑与华清宫长恨", List.of(
                                item("09:00 - 12:30", "sight", "秦始皇帝陵博物院（兵马俑）", "重点游览一号坑、三号坑、二号坑与铜车马厅。", "陕西省西安市临潼区秦陵北路", 120, "强烈建议提前预约官方讲解或听精讲团", 109.2784, 34.3841, 210),
                                item("13:00 - 14:30", "food", "临潼石榴汁与地道岐山臊子面", "酸辣鲜香的关中面食搭配冰镇鲜榨石榴汁。", "陕西省西安市临潼区秦唐大道", 55, "景区门口商业街需挑当地评分老店", 109.2545, 34.3812, 90),
                                item("16:30 - 19:30", "sight", "永宁门登城墙骑行看日落", "永宁门登城租双人自行车看鼓楼钟楼飞檐夕照。", "陕西省西安市碑林区南大街2号", 99, "城墙租车点通租通还，傍晚 5 点骑最舒适", 108.9472, 34.2528, 180)
                        )),
                        new DayPlan(2, "长安盛唐 · 陕历博与大唐不夜城", List.of(
                                item("09:30 - 12:30", "sight", "陕西历史博物馆", "参观周秦汉唐四个主展厅及大唐遗宝何家村专展。", "陕西省西安市雁塔区小寨东路91号", 30, "需提前 3-5 天在官方公众号准点预约", 108.9547, 34.2241, 180),
                                item("13:00 - 14:30", "food", "长安大牌档之长安味道", "尝葫芦鸡、毛笔酥、陕十三冰酪等经典特色陕菜。", "陕西省西安市雁塔区小寨", 110, "中午比晚上更容易排到座位", 108.9470, 34.2238, 90),
                                item("16:30 - 21:00", "sight", "大慈恩寺大雁塔 + 大唐不夜城", "日落赏北广场音乐喷泉，夜游盛唐演艺街与不倒翁表演。", "陕西省西安市雁塔区慈恩路46号", 40, "19:30 后演出最密集，穿平底鞋逛长街", 108.9642, 34.2194, 240)
                        )),
                        new DayPlan(3, "古城烟火 · 碑林洒金桥与钟鼓楼", List.of(
                                item("09:00 - 11:30", "food", "洒金桥早市扫街", "吃胖子甑糕、胡辣汤、腊牛肉夹馍配冰峰汽水。", "陕西省西安市莲湖区洒金桥", 45, "清晨八点半到十点烟火气最浓", 108.9369, 34.2673, 150),
                                item("13:30 - 16:30", "sight", "西安碑林博物馆与书院门", "赏颜真卿柳公权真迹石碑，买几枚拓片与手工文创。", "陕西省西安市碑林区三学街15号", 65, "书院门老街梧桐浓荫，适合慢慢淘宝", 108.9522, 34.2543, 180)
                        ))
                ),
                new BudgetBreakdown(780.0, 440.0, 220.0, 360.0, 100.0),
                List.of("陕西历史博物馆与兵马俑门票均实行严格实名制抢票，请第一时间锁定", "钟鼓楼夜游拍照可在开元商城五楼观景台免费拍全视角"),
                false, List.of(), null, 1900.0, true, "适中", List.of("历史人文", "地道美食")
        );

        TripPlan food2d = new TripPlan(
                "长安 2日碳水暴走美食线", "西安", 2, "2人", 1180.0,
                "两天吃遍回民街旁本地巷弄：洒金桥早点、东新街三绝、永兴坊摔碗酒与大雁塔夜景。",
                List.of(
                        new DayPlan(1, "早市碳水 + 夜色钟楼", List.of(
                                item("08:30 - 11:00", "food", "大皮院 & 洒金桥双街早点", "油茶麻花配热乎柿子糊塌、手掰羊肉泡馍。", "陕西省西安市莲湖区大皮院", 65, "自己手掰黄豆大小泡馍才最入味", 108.9401, 34.2654, 150),
                                item("14:30 - 17:30", "sight", "钟鼓楼广仁寺红墙", "顺小莲湖走西安唯一藏传红墙，看古城飞檐。", "陕西省西安市莲湖区西北一路152号", 0, "广仁寺红墙免费外景极具古风质感", 108.9325, 34.2738, 180),
                                item("18:30 - 21:00", "food", "钟楼小南门老城烧烤", "涮牛肚、烤油馍配冰峰，听城墙根下本地吉他弹唱。", "陕西省西安市莲湖区小南门", 95, "夜间烟火氛围热烈", 108.9396, 34.2533, 150)
                        )),
                        new DayPlan(2, "盛唐风华 + 永兴坊陕菜", List.of(
                                item("10:00 - 13:00", "sight", "大明宫国家遗址公园", "看丹凤门雄伟夯土台基，理解盛唐宫苑规模。", "陕西省西安市新城区自强东路585号", 60, "遗址区宽阔平坦，适合散步微风", 108.9630, 34.2891, 180),
                                item("14:30 - 17:30", "food", "永兴坊关中陕南美味集结", "尝子长煎饼、柞水洋芋糍粑，结束圆满吃货之旅。", "陕西省西安市新城区东新街中山门里", 85, "傍晚高铁返程离西安站非常近", 108.9678, 34.2625, 180)
                        ))
                ),
                new BudgetBreakdown(440.0, 420.0, 120.0, 110.0, 90.0),
                List.of("碳水密度高，建议每家小吃分食一份，留肚子多尝几种"),
                false, List.of(), null, 1180.0, true, "休闲", List.of("地道美食", "历史人文")
        );

        return new CityPreset(
                "xian", "西安", "盛唐古都 · 3天",
                "西安 · 十三朝古都与碳水江湖", "穿行秦俑战阵与盛唐长街灯火，在古城墙上迎长安夕照",
                "历史人文", "国内", "img/dest-xian.jpg", "3-5月 / 9-11月", "3-4天", 3, 1900,
                landmarks,
                List.of(
                        new RoutePreset("tpl-xa-history-3d", "盛唐探源 3日经典线", "84% 首游长安必选", "accent",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "兵马俑军阵 → 关中面食 → 永宁门城墙日落骑行"),
                                        new DaySummaryVO(2, "Day 2", "陕西历史博物馆 → 大雁塔 → 大唐不夜城灯海"),
                                        new DaySummaryVO(3, "Day 3", "洒金桥早市扫街 → 碑林博物馆 → 钟鼓楼")
                                ),
                                3, "3天2晚", "历史与夜市兼备", 1900, "标准舒适", history3d),
                        new RoutePreset("tpl-xa-food-2d", "长安吃货 2日烟火行", "本地人私藏老巷", "warm",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "大皮院早茶泡馍 → 广仁寺红墙 → 小南门夜市"),
                                        new DaySummaryVO(2, "Day 2", "大明宫遗址 → 永兴坊陕菜老字号")
                                ),
                                2, "2天1晚", "少排队多吃老巷", 1180, "轻松慢游", food2d)
                )
        );
    }

    private static CityPreset buildXiamen() {
        List<LandmarkPreset> landmarks = List.of(
                new LandmarkPreset("xm-gulangyu", "鼓浪屿风景区", "福建省厦门市思明区鼓浪屿", "img/dest-xiamen.jpg",
                        4.9, "2.9万人去过", "海上万国建筑博物馆，日光岩俯瞰红瓦绿树与菽庄花园海浪钢琴",
                        List.of("海岛风情", "必打卡"), "自然风光", 118.0672, 24.4443),
                new LandmarkPreset("xm-huandao", "环岛路沿海木栈道", "福建省厦门市思明区环岛南路", "img/dest-xiamen.jpg",
                        4.8, "2.1万人去过", "椰风海韵沿海骑行道，白城沙滩至黄厝看海上朝霞",
                        List.of("滨海骑行", "日出沙滩"), "自然风光", 118.1328, 24.4279),
                new LandmarkPreset("xm-nanputuo", "南普陀寺", "福建省厦门市思明区思明南路515号", "img/spot-hz-lingyin.jpg",
                        4.8, "1.8万人去过", "五老峰下千年闽南名刹，山间素饼礼赠与登高望海全景",
                        List.of("历史人文", "素饼伴手礼"), "人文古迹", 118.0968, 24.4414),
                new LandmarkPreset("xm-zengcuoan", "曾厝垵与沙坡尾避风坞", "福建省厦门市思明区大学路", "img/dest-chongqing.jpg",
                        4.6, "1.6万人去过", "老渔港改造艺术西区与地道沙茶面、海蛎煎夜市聚集地",
                        List.of("文艺街区", "闽南小吃"), "特色美食", 118.0880, 24.4352),
                new LandmarkPreset("xm-zhiwuyuan", "厦门园林植物园", "福建省厦门市思明区虎园路25号", "img/spot-hz-longjing.jpg",
                        4.7, "1.4万人去过", "热带雨林雾森仙境与沙生巨型仙人掌谷，出片绿意满满",
                        List.of("热带植物", "拍照打卡"), "自然风光", 118.1004, 24.4508)
        );

        TripPlan island4d = new TripPlan(
                "厦门海滨鼓浪屿 4日惬意游", "厦门", 4, "2人", 2400.0,
                "两天本岛看山看海吃闽南小吃，一天上鼓浪屿漫步万国老别墅，外加植物园仙雾与沙坡尾慢调。",
                List.of(
                        new DayPlan(1, "山海绿意 · 园林植物园与钟鼓索道", List.of(
                                item("09:00 - 12:00", "sight", "厦门园林植物园", "上午 9:30—11:00 看雨林世界准点喷雾光线丁达尔效应，再访多肉区。", "福建省厦门市思明区虎园路25号", 30, "从南门进山海电梯直上，几乎不爬陡坡", 118.1004, 24.4508, 180),
                                item("12:30 - 14:00", "food", "沙坡尾四里沙茶面 & 芋包", "浓郁花生酱沙茶汤底配鱿鱼大肠，再加一份脆嫩海蛎煎。", "福建省厦门市思明区大学路", 65, "避风坞水边文艺咖啡馆非常适合饭后歇脚", 118.0880, 24.4352, 90),
                                item("15:30 - 18:00", "sight", "山海健康步道看演武大桥日落", "走绝美“盼归塔”高架空中栈道，迎海上夕阳看白鹭起落。", "福建省厦门市思明区演武路", 0, "傍晚微凉海风吹拂体验最佳", 118.0865, 24.4328, 150)
                        )),
                        new DayPlan(2, "琴岛慢时光 · 鼓浪屿全景一日", List.of(
                                item("08:30 - 12:00", "sight", "鼓浪屿最美转角与日光岩", "邮轮中心厦鼓码头乘船登岛，登顶日光岩俯瞰红瓦海天一色。", "福建省厦门市思明区鼓浪屿", 85, "船票提前买“三丘田码头”航线最顺路", 118.0672, 24.4443, 210),
                                item("12:30 - 14:00", "food", "龙头路闽南海鲜与花生汤", "喝热甜醇浓花蛋汤配现炸五香卷与姜母鸭。", "福建省厦门市思明区鼓浪屿龙头路", 110, "买本地现做的林氏鱼丸做零嘴", 118.0714, 24.4465, 90),
                                item("14:30 - 17:30", "sight", "菽庄花园与港仔后海滨", "海上听潮钢琴博物馆，沿大德记浴场踩浪回望双子塔夜景。", "福建省厦门市思明区鼓浪屿港仔后路", 30, "夕阳返程坐晚航船票夜景绝美", 118.0652, 24.4398, 180)
                        )),
                        new DayPlan(3, "禅寺与海岸线 · 南普陀与环岛路", List.of(
                                item("09:00 - 11:30", "sight", "南普陀寺", "免费线上预约入寺礼佛，购正宗清甜素饼礼盒。", "福建省厦门市思明区思明南路515号", 0, "后山五老峰半山亭即可看全厦大红顶", 118.0968, 24.4414, 150),
                                item("14:30 - 18:00", "sight", "白城沙滩至黄厝环岛路骑行", "从音乐广场一直骑到椰风寨，脚踏细沙看隔岸海光。", "福建省厦门市思明区环岛南路", 35, "黄厝海滩海水清澈，清晨看日出同样出片", 118.1328, 24.4279, 180)
                        )),
                        new DayPlan(4, "老厦门市井 · 八市鲜味与十里长堤", List.of(
                                item("09:30 - 12:30", "food", "八市老厦门海鲜早市", "走开禾路看琳琅海味，来一碗热腾腾花生汤配手撕鸡、土笋冻。", "福建省厦门市思明区开禾路", 90, "老字号阿杰五香必尝", 118.0755, 24.4581, 150),
                                item("15:00 - 17:30", "sight", "集美学村与海上列车十里长堤", "看嘉庚飞檐南洋老建筑，坐地铁 1 号线体验海上悬浮感。", "福建省厦门市集美区银江路", 10, "地铁 1 号线集美学村至高崎段跨海视野开阔", 118.0962, 24.5720, 150)
                        ))
                ),
                new BudgetBreakdown(1120.0, 580.0, 260.0, 260.0, 180.0),
                List.of("鼓浪屿轮渡票旺季与周末务必提前 3 天在“屿见厦门”公众号预约", "环岛路日间阳光灿烂，备帽子、墨镜和轻便凉鞋"),
                false, List.of(), null, 2400.0, true, "休闲", List.of("自然风光", "地道美食", "拍照打卡")
        );

        TripPlan relax2d = new TripPlan(
                "厦门周末 2日听海漫游", "厦门", 2, "2人", 1400.0,
                "两天精华浓缩：首日上鼓浪屿听琴踩沙，次日植物园迷雾吸氧 + 沙坡尾品地道闽南下午茶。",
                List.of(
                        new DayPlan(1, "琴声海岛 · 鼓浪屿与八市晚餐", List.of(
                                item("09:00 - 15:30", "sight", "鼓浪屿万国建筑与日光岩", "避开喧嚣商业巷走复兴路老树林荫，看阳光穿透红砖别墅。", "福建省厦门市思明区鼓浪屿", 85, "自备饮用水随走随歇", 118.0672, 24.4443, 300),
                                item("17:00 - 19:30", "food", "中山路 & 八市本地老海鲜馆", "品尝清蒸东星斑、酱油水小管与姜母鸭。", "福建省厦门市思明区中山路", 150, "餐后走去轮渡夜望海上灯光", 118.0755, 24.4581, 150)
                        )),
                        new DayPlan(2, "绿野海湾 · 植物园与黄厝海岸", List.of(
                                item("09:30 - 12:30", "sight", "植物园热带雨林雾森", "清晨走入林间薄雾仙境拍照，呼吸清新负氧离子。", "福建省厦门市思明区虎园路25号", 30, "南门进最不费腿力", 118.1004, 24.4508, 180),
                                item("14:30 - 17:30", "sight", "黄厝海边咖啡 & 沙坡尾晚风", "面向大海点一杯海盐拿铁，看涨潮白浪惬意返程。", "福建省厦门市思明区黄厝海滩", 70, "高铁厦门站就在本岛，离开十分顺畅", 118.1510, 24.4392, 180)
                        ))
                ),
                new BudgetBreakdown(640.0, 400.0, 140.0, 120.0, 100.0),
                List.of("本岛动车站优先选「厦门站」就在市中心思明区，离鼓浪屿轮渡更近"),
                false, List.of(), null, 1400.0, true, "休闲", List.of("自然风光", "拍照打卡")
        );

        return new CityPreset(
                "xiamen", "厦门", "鹭岛听海 · 4天",
                "厦门 · 海上花园与闽南慢曲", "在鼓浪屿老别墅与环岛木栈道间迎海风，品一口沙茶花生的醇香",
                "自然风光", "国内", "img/dest-xiamen.jpg", "3-5月 / 10-12月", "3-4天", 4, 2400,
                landmarks,
                List.of(
                        new RoutePreset("tpl-xm-island-4d", "鹭岛海滨 4日经典游", "87% 度假客首选", "accent",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "厦门植物园雾森 → 沙坡尾美食 → 演武大桥日落"),
                                        new DaySummaryVO(2, "Day 2", "鼓浪屿日光岩 → 菽庄花园 → 八市海鲜早市"),
                                        new DaySummaryVO(3, "Day 3", "南普陀寺 → 白城黄厝环岛骑行 → 集美跨海列车")
                                ),
                                4, "4天3晚", "海岛人文全解锁", 2400, "轻松慢游", island4d),
                        new RoutePreset("tpl-xm-relax-2d", "听海小憩 2日精简线", "双休快充海景", "warm",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "鼓浪屿老建筑慢走 → 八市酱油水海鲜夜宵"),
                                        new DaySummaryVO(2, "Day 2", "雨林植物园 → 黄厝沙滩海边咖啡")
                                ),
                                2, "2天1晚", "机场动车零折腾", 1400, "轻松慢游", relax2d)
                )
        );
    }

    private static CityPreset buildOsaka() {
        List<LandmarkPreset> landmarks = List.of(
                new LandmarkPreset("os-castle", "大阪城公园", "日本大阪府大阪市中央区大阪城1-1", "img/dest-osaka.jpg",
                        4.8, "2.5万人去过", "天守阁巍峨石垣与护城河樱林交相辉映，关西必打卡地标",
                        List.of("历史地标", "春日赏樱"), "人文古迹", 135.5259, 34.6873),
                new LandmarkPreset("os-dotonbori", "道顿堀美食街", "日本大阪府大阪市中央区道顿堀", "img/dest-osaka.jpg",
                        4.9, "3.1万人去过", "霓虹倒映运河，章鱼烧、大阪烧与蟹道乐齐聚的关西美食心脏",
                        List.of("美食天堂", "夜游首选"), "特色美食", 135.5013, 34.6687),
                new LandmarkPreset("os-usj", "日本环球影城 (USJ)", "日本大阪府大阪市此花区樱岛2-1-33", "img/banner-hero.jpg",
                        4.9, "2.8万人去过", "超级任天堂世界与哈利波特魔法城堡，沉浸式主题乐园体验",
                        List.of("主题乐园", "亲子必玩"), "亲子游乐", 135.4323, 34.6654),
                new LandmarkPreset("os-shinsaibashi", "心斋桥筋商店街", "日本大阪府大阪市中央区心斋桥筋", "img/dest-osaka.jpg",
                        4.7, "2.2万人去过", "百年拱廊商业街，一站式选购药妆服饰与日式和果子伴手礼",
                        List.of("购物休闲", "步行友好"), "购物休闲", 135.5011, 34.6745)
        );

        TripPlan osaka4d = new TripPlan(
                "大阪关西 4日美食购物经典线", "大阪", 4, "2人", 4800.0,
                "串联大阪城天守阁、道顿堀夜景美食、环球影城狂欢与心斋桥购物，体验热情松弛的关西烟火。",
                List.of(
                        new DayPlan(1, "古今大阪 · 大阪城公园与道顿堀夜宵", List.of(
                                item("10:00 - 12:30", "sight", "大阪城公园与天守阁", "漫步西之丸庭园，登天守阁俯瞰大阪市景与护城河石垣。", "大阪府大阪市中央区大阪城1-1", 40, "可购大阪周游卡免门票并含地铁通乘", 135.5259, 34.6873, 150),
                                item("13:30 - 16:30", "sight", "黑门市场 & 日本桥动漫街", "品尝现烤海鲜与关东煮，顺逛日本桥动漫模型店铺。", "大阪府大阪市中央区日本桥", 180, "黑门市场上午至午后摊位最全", 135.5063, 34.6651, 150),
                                item("18:00 - 20:30", "food", "道顿堀运河夜景与大阪烧", "打卡格力高奔跑人招牌，品尝现煎章鱼烧与铁板大阪烧。", "大阪府大阪市中央区道顿堀", 220, "乘道顿堀水上观光船从河面看夜景超惬意", 135.5013, 34.6687, 150)
                        )),
                        new DayPlan(2, "奇幻狂欢 · 日本环球影城全日", List.of(
                                item("08:30 - 19:00", "sight", "日本环球影城 (USJ)", "早入园直奔超级任天堂世界与哈利波特禁忌之旅。", "大阪府大阪市此花区樱岛2-1-33", 680, "建议提前下载官方 App 预约整理券", 135.4323, 34.6654, 540),
                                item("19:30 - 21:00", "food", "环球影城港湾餐厅晚餐", "乐园出口美食街享用日式炸猪排或拉面。", "大阪府大阪市此花区岛屋", 150, "闭园前错峰离园更省时", 135.4368, 34.6672, 90)
                        )),
                        new DayPlan(3, "高空视野 · 通天阁与梅田蓝天大厦", List.of(
                                item("10:00 - 12:30", "sight", "新世界通天阁与串炸老街", "感受昭和怀旧街景，品尝外酥里嫩的新世界串炸。", "大阪府大阪市浪速区惠美须东", 120, "注意串炸蘸酱不可二次回蘸", 135.5063, 34.6525, 150),
                                item("16:30 - 19:30", "sight", "梅田蓝天大厦空中庭园", "黄昏登 39 层露天展望台看大阪湾落日与城市灯海。", "大阪府大阪市北区大淀中1-1-88", 90, "日落前 30 分钟抵达兼看白天与夜景", 135.4904, 34.7053, 180)
                        )),
                        new DayPlan(4, "买买买收尾 · 心斋桥购物 & 机场返程", List.of(
                                item("10:00 - 14:00", "sight", "心斋桥筋 & 难波公园", "选购人气伴手礼与服饰，随后乘南海电铁直达关西机场。", "大阪府大阪市中央区心斋桥筋", 300, "难波站南海特急 38 分钟直达关西机场", 135.5011, 34.6745, 210)
                        ))
                ),
                new BudgetBreakdown(1900.0, 1100.0, 620.0, 880.0, 300.0),
                List.of("提前准备交通 IC 卡（ICOCA）绑定手机，关西地铁公交一卡通", "道顿堀与心斋桥步行可达，酒店优先选难波或心斋桥站旁"),
                false, List.of(), null, 4800.0, true, "适中", List.of("地道美食", "购物休闲", "主题乐园")
        );

        TripPlan osaka3d = new TripPlan(
                "大阪美食慢游 3日精华", "大阪", 3, "2人", 3600.0,
                "主打吃喝逛拍的轻松 3 天，涵盖大阪城、黑门市场、道顿堀、通天阁与心斋桥。",
                List.of(
                        new DayPlan(1, "城郭与运河 · 大阪城 + 道顿堀", List.of(
                                item("10:00 - 13:00", "sight", "大阪城公园漫步", "绕护城河欣赏四季景致并登天守阁。", "大阪府大阪市中央区大阪城1-1", 40, "上午光线柔和适合拍城堡倒影", 135.5259, 34.6873, 180),
                                item("17:30 - 20:30", "food", "道顿堀夜市巡礼", "一路打卡章鱼烧、拉面与法善寺横丁。", "大阪府大阪市中央区道顿堀", 200, "法善寺小巷石板路氛围感十足", 135.5013, 34.6687, 150)
                        )),
                        new DayPlan(2, "市井百味 · 黑门市场 + 中崎町文艺街", List.of(
                                item("09:30 - 12:30", "food", "黑门市场鲜食早午餐", "海胆、和牛串、草莓大福一次尝遍。", "大阪府大阪市中央区日本桥", 180, "避开正午高峰更有位", 135.5063, 34.6651, 150),
                                item("14:30 - 18:00", "sight", "中崎町复古咖啡街区", "在木屋老巷里喝手冲咖啡逛手作杂货。", "大阪府大阪市北区中崎西", 90, "距梅田仅一站地铁，清静好拍", 135.5068, 34.7068, 180)
                        )),
                        new DayPlan(3, "购物满载 · 心斋桥 & 梅田", List.of(
                                item("10:00 - 15:00", "sight", "心斋桥商店街采买", "轻松挑选伴手礼后乘电铁赴机场。", "大阪府大阪市中央区心斋桥筋", 260, "记得随身带护照办理免税", 135.5011, 34.6745, 240)
                        ))
                ),
                new BudgetBreakdown(1400.0, 920.0, 480.0, 420.0, 380.0),
                List.of("大阪市内地铁日票在周末更划算"),
                false, List.of(), null, 3600.0, true, "休闲", List.of("地道美食", "购物休闲")
        );

        return new CityPreset(
                "osaka", "大阪", "关西美食 · 4天",
                "大阪 · 关西美食与霓虹烟火", "天守阁樱花、道顿堀夜景与环球影城欢乐，感受热情松弛的关西都会",
                "美食休闲", "国际", "img/dest-osaka.jpg", "3-5月 / 10-11月", "3-4天", 4, 4800,
                landmarks,
                List.of(
                        new RoutePreset("tpl-osaka-4d", "关西美食购物 4日经典线", "88% 首次赴日首选", "accent",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "大阪城天守阁 → 黑门市场 → 道顿堀夜景"),
                                        new DaySummaryVO(2, "Day 2", "日本环球影城 (USJ) 整日畅玩"),
                                        new DaySummaryVO(3, "Day 3", "新世界通天阁 → 梅田蓝天大厦日落")
                                ),
                                4, "4天3晚", "美食乐园兼顾", 4800, "标准舒适", osaka4d),
                        new RoutePreset("tpl-osaka-3d", "大阪美食慢游 3日精华", "不赶乐园更轻松", "warm",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "大阪城公园 → 法善寺横丁 → 道顿堀"),
                                        new DaySummaryVO(2, "Day 2", "黑门市场早午餐 → 中崎町文艺咖啡"),
                                        new DaySummaryVO(3, "Day 3", "心斋桥购物 → 关西机场返程")
                                ),
                                3, "3天2晚", "纯美食街区慢逛", 3600, "轻松慢游", osaka3d)
                )
        );
    }

    private static CityPreset buildKyoto() {
        List<LandmarkPreset> landmarks = List.of(
                new LandmarkPreset("ky-kiyomizu", "清水寺与二三年坂", "日本京都府京都市东山区清水1-294", "img/dest-kyoto.jpg",
                        4.9, "2.9万人去过", "悬空木造清水舞台俯瞰古都四季红叶与樱雪，石板坡道古韵十足",
                        List.of("世界遗产", "必打卡"), "人文古迹", 135.7850, 34.9949),
                new LandmarkPreset("ky-fushimi", "伏见稻荷大社", "日本京都府京都市伏见区深草薮之内町68", "img/dest-osaka.jpg",
                        4.9, "2.6万人去过", "绵延山林的朱红千本鸟居隧道，清晨光影绝美",
                        List.of("千本鸟居", "摄影机位"), "人文古迹", 135.7727, 34.9671),
                new LandmarkPreset("ky-arashiyama", "岚山竹林与渡月桥", "日本京都府京都市右京区嵯峨天龙寺", "img/spot-hz-longjing.jpg",
                        4.8, "2.1万人去过", "翠绿竹海小径穿行清风，乘嵯峨野小火车赏保津川溪谷",
                        List.of("自然风光", "古刹竹海"), "自然风光", 135.6761, 35.0116),
                new LandmarkPreset("ky-gion", "花见小路与鸭川", "日本京都府京都市东山区祇园町南侧", "img/dest-hangzhou.jpg",
                        4.7, "1.9万人去过", "暮色中的京都町屋花灯与鸭川纳凉河岸，邂逅传统和风夜色",
                        List.of("古街夜景", "和风体验"), "人文古迹", 135.7751, 35.0037)
        );

        TripPlan kyoto3d = new TripPlan(
                "京都千年古刹 3日风雅游", "京都", 3, "2人", 4200.0,
                "串联清水寺、伏见稻荷千本鸟居、岚山竹林小火车与鸭川暮色，细品千年平安古都。",
                List.of(
                        new DayPlan(1, "东山古韵 · 清水寺与祇园花见小路", List.of(
                                item("08:30 - 11:30", "sight", "清水寺与三年坂二年坂", "早起避开人潮逛清水舞台，沿石板坂道品尝抹茶甜品。", "京都府京都市东山区清水1-294", 30, "早上 8 点前坡道店铺刚开，拍照最清净", 135.7850, 34.9949, 180),
                                item("12:30 - 14:00", "food", "祇园京怀石午间定食", "品尝京都豆腐料理与季节旬味定食。", "京都府京都市东山区祇园", 190, "午间定食性价比远高于晚餐", 135.7751, 35.0037, 90),
                                item("16:30 - 19:30", "sight", "八坂神社至鸭川河畔漫步", "傍晚灯笼亮起后走过花见小路，坐在鸭川河堤吹风。", "京都府京都市东山区祇园町", 0, "请勿在私人町屋巷道内对行人近距离拍照", 135.7785, 35.0036, 150)
                        )),
                        new DayPlan(2, "山林秘境 · 岚山竹林与金阁寺", List.of(
                                item("09:00 - 13:00", "sight", "岚山渡月桥与竹林小径", "乘嵯峨野观光小火车赏峡谷，穿行天龙寺北门竹林。", "京都府京都市右京区嵯峨", 80, "岚山早九点光线穿透竹叶最柔和", 135.6761, 35.0116, 210),
                                item("15:00 - 17:00", "sight", "金阁寺（鹿苑寺）", "看金箔舍利殿倒映镜湖池的夕阳金光。", "京都府京都市北区金阁寺町1", 30, "下午三点半顺光拍摄金色倒影最佳", 135.7292, 35.0394, 120)
                        )),
                        new DayPlan(3, "朱红鸟居 · 伏见稻荷与锦市场", List.of(
                                item("08:00 - 11:00", "sight", "伏见稻荷大社千本鸟居", "沿着朱红鸟居步道登至四辻观景台俯瞰京都盆地。", "京都府京都市伏见区深草薮之内町68", 0, "往山上多走 15 分钟即可独享无人鸟居", 135.7727, 34.9671, 150),
                                item("12:00 - 14:30", "food", "锦市场“京都的厨房”扫街", "尝现烤鳗鱼串、豆乳甜甜圈与抹茶冰淇淋。", "京都府京都市中京区锦小路通", 120, "注意不要边走边吃，需在摊位指定区享用", 135.7649, 35.0050, 120)
                        ))
                ),
                new BudgetBreakdown(1650.0, 950.0, 520.0, 720.0, 360.0),
                List.of("京都寺院多以公交和地铁接驳，穿好走的平底鞋", "大阪往返京都乘坐 JR 新快速或阪急电铁仅 30-45 分钟"),
                false, List.of(), null, 4200.0, true, "休闲", List.of("历史人文", "自然风光", "拍照打卡")
        );

        TripPlan kyoto2d = new TripPlan(
                "京都古都 2日轻慢旅", "京都", 2, "2人", 2800.0,
                "两天精选东山清水寺、鸭川日落与伏见稻荷千本鸟居，适合从大阪顺游。",
                List.of(
                        new DayPlan(1, "东山经典 · 清水寺至鸭川", List.of(
                                item("09:30 - 13:00", "sight", "清水寺与二三年坂", "慢逛古刹坡道与手作陶艺小店。", "京都府京都市东山区清水1-294", 30, "穿浅色系衣物与木建筑很搭", 135.7850, 34.9949, 180),
                                item("17:00 - 19:30", "sight", "花见小路与鸭川晚餐", "夕阳下沿先斗町寻一家京料理小馆。", "京都府京都市中京区先斗町", 180, "河岸餐厅夏季有纳凉床体验", 135.7712, 35.0058, 150)
                        )),
                        new DayPlan(2, "千本鸟居 · 伏见稻荷与宇治抹茶", List.of(
                                item("08:30 - 11:30", "sight", "伏见稻荷大社", "清晨打卡千本鸟居红廊。", "京都府京都市伏见区", 0, "JR 奈良线直达宇治仅需 20 分钟", 135.7727, 34.9671, 150),
                                item("13:00 - 16:00", "food", "宇治平等院与抹茶老铺", "参观平等院凤凰堂并品尝正宗宇治抹茶圣代。", "京都府宇治市宇治莲华116", 110, "宇治川风光清幽很适合散步", 135.8077, 34.8893, 180)
                        ))
                ),
                new BudgetBreakdown(1050.0, 680.0, 360.0, 460.0, 250.0),
                List.of("大阪梅田或京都站出发均可当天往返或住一晚町屋"),
                false, List.of(), null, 2800.0, true, "休闲", List.of("历史人文", "地道美食")
        );

        return new CityPreset(
                "kyoto", "京都", "千年古都 · 3天",
                "京都 · 清水红叶与平安古韵", "晨访千本鸟居与清水木台，暮看鸭川花灯与宇治茶香",
                "历史人文", "国际", "img/dest-kyoto.jpg", "3-4月 / 11月", "2-3天", 3, 4200,
                landmarks,
                List.of(
                        new RoutePreset("tpl-kyoto-3d", "千年古刹 3日风雅游", "84% 人文与摄影首选", "accent",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "清水寺二三年坂 → 祇园花见小路 → 鸭川"),
                                        new DaySummaryVO(2, "Day 2", "岚山竹林小火车 → 金阁寺镜湖夕照"),
                                        new DaySummaryVO(3, "Day 3", "伏见稻荷千本鸟居 → 锦市场美食扫街")
                                ),
                                3, "3天2晚", "古建园林全覆盖", 4200, "轻松慢游", kyoto3d),
                        new RoutePreset("tpl-kyoto-2d", "古都抹茶 2日轻慢旅", "大阪顺游最省心", "warm",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "清水寺古街 → 先斗町鸭川夜景"),
                                        new DaySummaryVO(2, "Day 2", "伏见稻荷鸟居 → 宇治平等院品茶")
                                ),
                                2, "2天1晚", "精华不累脚", 2800, "轻松慢游", kyoto2d)
                )
        );
    }

    private static CityPreset buildTokyo() {
        List<LandmarkPreset> landmarks = List.of(
                new LandmarkPreset("ty-sensoji", "浅草寺与晴空塔", "日本东京都台东区浅草2-3-1", "img/banner-hero.jpg",
                        4.8, "3.0万人去过", "雷门大灯笼与仲见世传统老铺，远眺东京晴空塔都会天际线",
                        List.of("古今交融", "必打卡"), "人文古迹", 139.7966, 35.7148),
                new LandmarkPreset("ty-shibuya", "涩谷 SKY 展望台", "日本东京都涩谷区涩谷2-24-12", "img/dest-osaka.jpg",
                        4.9, "2.7万人去过", "46 层 360° 全景玻璃屋顶，黄昏同框十字路口与富士山剪影",
                        List.of("城市天际线", "日落绝美"), "自然风光", 139.7020, 35.6584),
                new LandmarkPreset("ty-shinjuku", "新宿御苑与歌舞伎町", "日本东京都新宿区内藤町11", "img/spot-hz-longjing.jpg",
                        4.8, "2.2万人去过", "闹市中的皇室庭园樱林，夜晚串烧居酒屋体会东京不夜城",
                        List.of("都市绿洲", "夜生活"), "自然风光", 139.7100, 35.6852),
                new LandmarkPreset("ty-ginza", "银座与筑地场外市场", "日本东京都中央区银座4丁目", "img/dest-hangzhou.jpg",
                        4.7, "2.0万人去过", "清晨筑地鲜甜海鲜丼，午后银座百年百货与艺术书店漫步",
                        List.of("美食购物", "都会风尚"), "购物休闲", 139.7667, 35.6717)
        );

        TripPlan tokyo4d = new TripPlan(
                "东京都会 4日全景漫游", "东京", 4, "2人", 5600.0,
                "涵盖浅草寺、银座、涩谷 SKY 日落、新宿御苑与镰仓海岸线，感受东京的现代与温柔。",
                List.of(
                        new DayPlan(1, "下町风情 · 浅草寺与银座灯火", List.of(
                                item("09:30 - 12:30", "sight", "浅草寺雷门与隅田川", "穿过仲见世老街尝现烤人形烧，沿隅田公园看晴空塔。", "东京都台东区浅草2-3-1", 0, "十点前抵达雷门人流较少", 139.7966, 35.7148, 150),
                                item("14:30 - 18:30", "sight", "银座步行者天国与伊东屋", "逛百年文具店、茑屋书店与时尚百货橱窗。", "东京都中央区银座4丁目", 220, "周末午后中央通改为纯步行街", 139.7667, 35.6717, 180)
                        )),
                        new DayPlan(2, "潮流心脏 · 明治神宫与涩谷 SKY", List.of(
                                item("09:30 - 12:00", "sight", "明治神宫森林参道与原宿", "在繁华原宿旁感受参天古木的宁静神宫。", "东京都涩谷区代代木神园町1-1", 0, "参道碎石路舒适好走", 139.6993, 35.6764, 150),
                                item("16:30 - 19:30", "sight", "涩谷 SKY 高空日落", "提前锁定 16:30 入场时段，一次收尽昼、暮、夜三景。", "东京都涩谷区涩谷2-24-12", 140, "务必提前 2-4 周官网抢日落时段票", 139.7020, 35.6584, 150)
                        )),
                        new DayPlan(3, "海风青春 · 镰仓高校前与江之岛", List.of(
                                item("09:30 - 17:30", "sight", "江之电镰仓一日漫游", "乘复古绿色电车穿梭海边铁道与长谷寺紫阳花庭园。", "神奈川县镰仓市", 180, "天气晴朗时江之岛夕阳可远眺富士山", 139.4958, 35.3067, 420)
                        )),
                        new DayPlan(4, "味蕾收尾 · 筑地早市与新宿御苑", List.of(
                                item("08:30 - 11:30", "food", "筑地场外市场海鲜早市", "品尝厚切玉子烧、鲜甜海鲜丼与炭烤扇贝。", "东京都中央区筑地4-16-2", 200, "趁早去免排队", 139.7709, 35.6655, 150),
                                item("13:00 - 15:30", "sight", "新宿御苑散步后赴机场", "在草坪大树下晒太阳歇脚，乘成田特快轻松返程。", "东京都新宿区内藤町11", 30, "新宿站直达羽田/成田机场选择多", 139.7100, 35.6852, 120)
                        ))
                ),
                new BudgetBreakdown(2400.0, 1300.0, 680.0, 820.0, 400.0),
                List.of("涩谷 SKY 日落门票紧俏，建议确定日期后立即预订", "东京地铁网络发达，使用手机西瓜卡 Suica 最省心"),
                false, List.of(), null, 5600.0, true, "适中", List.of("拍照打卡", "购物休闲", "自然风光")
        );

        TripPlan tokyo3d = new TripPlan(
                "东京经典 3日轻漫游", "东京", 3, "2人", 4300.0,
                "三天浓缩浅草、银座、新宿御苑与涩谷 SKY，交通零折腾。",
                List.of(
                        new DayPlan(1, "传统与繁华 · 浅草 + 银座", List.of(
                                item("10:00 - 13:00", "sight", "浅草寺祈福", "游览浅草寺并乘水上巴士至台场。", "东京都台东区浅草2-3-1", 80, "隅田川游船视野开阔", 139.7966, 35.7148, 180),
                                item("15:00 - 19:00", "sight", "银座逛街与日料晚餐", "精致日料小馆享用寿喜烧。", "东京都中央区银座", 260, "傍晚银座灯光氛围极佳", 139.7667, 35.6717, 180)
                        )),
                        new DayPlan(2, "潮流与日落 · 原宿 + 涩谷 SKY", List.of(
                                item("10:00 - 14:00", "sight", "明治神宫与表参道建筑巡礼", "绿荫参道漫步后沿着表参道喝精品咖啡。", "东京都涩谷区表参道", 100, "街区建筑极具设计感", 139.7080, 35.6652, 180),
                                item("16:30 - 19:00", "sight", "涩谷 SKY 全景展望", "俯瞰世界最繁忙十字路口夜景。", "东京都涩谷区涩谷2-24-12", 140, "天台风大注意防风", 139.7020, 35.6584, 150)
                        )),
                        new DayPlan(3, "早市鲜味 · 筑地 + 上野公园", List.of(
                                item("09:00 - 14:00", "food", "筑地海鲜早市与上野美术馆", "品尝完鲜美刺身后逛上野公园博物馆群。", "东京都台东区上野公园", 180, "京成 Skyliner 41 分钟直达成田机场", 139.7745, 35.7140, 240)
                        ))
                ),
                new BudgetBreakdown(1750.0, 1050.0, 480.0, 620.0, 400.0),
                List.of("上野站往返成田机场非常便捷"),
                false, List.of(), null, 4300.0, true, "休闲", List.of("购物休闲", "地道美食")
        );

        return new CityPreset(
                "tokyo", "东京", "现代都会 · 4天",
                "东京 · 晴空霓虹与浅草和风", "从浅草雷门到涩谷 SKY 高空落日，一键解锁都会潮流与镰仓海风",
                "自然风光", "国际", "img/banner-hero.jpg", "3-5月 / 10-12月", "3-5天", 4, 5600,
                landmarks,
                List.of(
                        new RoutePreset("tpl-tokyo-4d", "东京镰仓 4日全景漫游", "89% 都会自由行首选", "accent",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "浅草寺雷门 → 隅田川 → 银座街区"),
                                        new DaySummaryVO(2, "Day 2", "明治神宫 → 表参道 → 涩谷 SKY 日落"),
                                        new DaySummaryVO(3, "Day 3", "镰仓高校前江之电 → 江之岛海景夕阳")
                                ),
                                4, "4天3晚", "都会海风全囊括", 5600, "标准舒适", tokyo4d),
                        new RoutePreset("tpl-tokyo-3d", "东京经典 3日轻漫游", "市内精华不绕路", "warm",
                                List.of(
                                        new DaySummaryVO(1, "Day 1", "浅草寺祈福 → 银座寿喜烧晚餐"),
                                        new DaySummaryVO(2, "Day 2", "明治神宫表参道 → 涩谷 SKY 夜景"),
                                        new DaySummaryVO(3, "Day 3", "筑地海鲜早市 → 上野公园")
                                ),
                                3, "3天2晚", "紧凑高效逛吃", 4300, "轻松慢游", tokyo3d)
                )
        );
    }
}
