package com.example.ylysh.config;

import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.AdminUser;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.AdminUserService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
import com.example.ylysh.service.IotDeviceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.time.YearMonth;
import java.util.List;

/**
 * 开发环境首次启动时初始化演示老人档案与账号，已存在则跳过。
 * <p>
 * 仅 dev 环境生效，避免生产环境自动创建 123456 弱口令账号。
 */
@Slf4j
@Component
@Profile("dev")
@RequiredArgsConstructor
public class DemoDataInitializer implements CommandLineRunner {

    private final ElderService elderService;
    private final FamilyUserService familyUserService;
    private final FamilyElderService familyElderService;
    private final CommunityUserService communityUserService;
    private final AdminUserService adminUserService;
    private final IotDeviceService iotDeviceService;
    private final JdbcTemplate jdbcTemplate;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @Override
    public void run(String... args) {
        if (elderService.count() == 0) {
            elderService.save(buildElder("王秀兰", 78, "13800000001"));
            elderService.save(buildElder("李建国", 81, "13800000002"));
            elderService.save(buildElder("张桂芳", 76, "13800000003"));
            log.info("已初始化 3 位老人档案");
        }

        ensureElderAccounts();
        ensureCommunityAccounts();
        ensureAdminAccount();
        ensureIotDevices();
        ensureExtensionSeeds();

        if (familyUserService.count() > 0) {
            return;
        }

        List<Elder> elders = elderService.list();
        Long elderA = elders.get(0).getId();
        Long elderB = elders.size() > 1 ? elders.get(1).getId() : elderA;

        createDemoUser("wang", "123456", "王女士（大女儿）", "13900000001", elderA, "女儿");
        createDemoUser("li", "123456", "李先生（儿子）", "13900000002", elderB, "儿子");
        log.info("已初始化演示家属账号：wang/123456（绑定{}），li/123456（绑定{}）",
                elders.get(0).getName(), elders.size() > 1 ? elders.get(1).getName() : "同左");
    }

    /**
     * Flyway 种子只对迁移时已存在的社区生效；这里为全新安装或新增社区补齐
     * 本月 KPI 目标与邻里志愿者演示数据，已存在则跳过。
     */
    private void ensureExtensionSeeds() {
        List<String> communities = jdbcTemplate.queryForList(
                "SELECT DISTINCT community FROM elder WHERE deleted = 0 AND community IS NOT NULL AND community <> ''",
                String.class);
        String period = YearMonth.now().toString();
        for (String community : communities) {
            Integer targets = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM community_kpi_target WHERE community = ? AND period = ?",
                    Integer.class, community, period);
            if (targets == null || targets == 0) {
                jdbcTemplate.update("""
                        INSERT INTO community_kpi_target (community, metric, target_value, period, created_at, updated_at)
                        VALUES (?, 'adherence', 85, ?, NOW(), NOW()), (?, 'sla', 95, ?, NOW(), NOW()),
                               (?, 'family_bind', 80, ?, NOW(), NOW()), (?, 'visit_done', 90, ?, NOW(), NOW())
                        """, community, period, community, period, community, period, community, period);
            }
            Integer volunteers = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM community_volunteer WHERE community = ?", Integer.class, community);
            if (volunteers == null || volunteers == 0) {
                String address = community + "邻里中心";
                jdbcTemplate.update("""
                        INSERT INTO community_volunteer (community, name, phone, address, lat, lng, skill, status, created_at)
                        VALUES (?, '张桂芳', '13800000011', ?, 39.921500, 116.443000, '陪同就医、代买药品', 1, NOW()),
                               (?, '李建国', '13800000012', ?, 39.924800, 116.447600, '上门探视、简单维修', 1, NOW()),
                               (?, '王秀兰', '13800000013', ?, 39.918200, 116.439800, '做饭送餐、情绪陪伴', 1, NOW())
                        """, community, address, community, address, community, address);
            }
        }
    }

    /**
     * 为还没有登录账号的老人补一个老人端账号：elder{id} / 123456。
     */
    private void ensureElderAccounts() {
        for (Elder elder : elderService.list()) {
            if (elder.getUsername() != null && !elder.getUsername().isBlank()) {
                continue;
            }
            Elder update = new Elder();
            update.setId(elder.getId());
            update.setUsername("elder" + elder.getId());
            update.setPassword(passwordEncoder.encode("123456"));
            if (elder.getBindCode() == null || elder.getBindCode().isBlank()) {
                update.setBindCode(newBindCode());
            }
            elderService.updateById(update);
            log.info("已为老人 {} 初始化老人端账号：elder{} / 123456", elder.getName(), elder.getId());
        }
    }

    /**
     * 社区工作台演示账号：网格员 grid01、社区医生 doctor01、社区管理员 admin01，密码均为 123456。
     */
    private void ensureCommunityAccounts() {
        if (communityUserService.count() > 0) {
            ensureCommunityAdmin();
            return;
        }
        createCommunityUser("grid01", "张敏", "grid", "13900000001");
        createCommunityUser("doctor01", "陈医生", "doctor", "13900000002");
        createCommunityUser("admin01", "社区管理员", "admin", "13900000003");
        log.info("已初始化社区演示账号：grid01 / doctor01 / admin01（密码 123456）");
    }

    /** 老库升级时补齐管理员账号，便于演示团队管理与账号维护 */
    private void ensureCommunityAdmin() {
        if (communityUserService.findByUsername("admin01") != null) {
            return;
        }
        createCommunityUser("admin01", "社区管理员", "admin", "13900000003");
        log.info("已补齐社区管理员演示账号：admin01 / 123456");
    }

    private void createCommunityUser(String username, String realName, String role, String phone) {
        CommunityUser user = new CommunityUser();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode("123456"));
        user.setRealName(realName);
        user.setRole(role);
        user.setCommunity("朝阳社区");
        user.setPhone(phone);
        user.setStatus(1);
        communityUserService.save(user);
    }

    /**
     * 管理后台演示账号：admin / 123456（仅 dev 环境创建）。
     */
    private void ensureAdminAccount() {
        if (adminUserService.findByUsername("admin") != null) {
            return;
        }
        AdminUser admin = new AdminUser();
        admin.setUsername("admin");
        admin.setPassword(passwordEncoder.encode("123456"));
        admin.setRealName("系统管理员");
        admin.setStatus(1);
        adminUserService.save(admin);
        log.info("已初始化管理后台演示账号：admin / 123456");
    }

    /**
     * 为每位老人补齐智能药盒与智能手环，已存在则跳过。
     */
    private void ensureIotDevices() {
        for (Elder elder : elderService.list()) {
            ensureDevice(elder, "box", "MedBox S1", "BOX-");
            ensureDevice(elder, "band", "CareBand W2", "BAND-");
        }
    }

    private void ensureDevice(Elder elder, String type, String model, String prefix) {
        long exists = iotDeviceService.count(com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<IotDevice>lambdaQuery()
                .eq(IotDevice::getElderId, elder.getId())
                .eq(IotDevice::getDeviceType, type));
        if (exists > 0) {
            return;
        }
        IotDevice device = new IotDevice();
        device.setDeviceSn(prefix + "E" + elder.getId() + "-001");
        device.setElderId(elder.getId());
        device.setDeviceType(type);
        device.setDeviceName(elder.getName() + ("box".equals(type) ? "的智能药盒" : "的智能手环"));
        device.setModel(model);
        device.setStatus(1);
        device.setBattery(80);
        device.setFirmware("box".equals(type) ? "v2.3.1" : "v1.8.0");
        iotDeviceService.save(device);
        log.info("已为老人 {} 初始化 {} 设备：{}", elder.getName(), type, device.getDeviceSn());
    }


    private Elder buildElder(String name, int age, String phone) {
        Elder elder = new Elder();
        elder.setName(name);
        elder.setAge(age);
        elder.setPhone(phone);
        elder.setCommunity("朝阳社区");
        elder.setBindCode(newBindCode());
        return elder;
    }

    /** 生成 6 位家属绑定码，家属须凭码申请绑定 */
    private String newBindCode() {
        return String.format("%06d", java.util.concurrent.ThreadLocalRandom.current().nextInt(100000, 1000000));
    }

    private void createDemoUser(String username, String rawPassword, String nickname, String phone,
                               Long elderId, String relation) {
        FamilyUser user = new FamilyUser();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode(rawPassword));
        user.setNickname(nickname);
        user.setPhone(phone);
        familyUserService.save(user);
        familyElderService.bind(user.getId(), elderId, relation);
    }
}
