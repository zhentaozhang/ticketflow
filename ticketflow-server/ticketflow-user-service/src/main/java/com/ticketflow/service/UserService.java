package com.ticketflow.service;

import cn.hutool.core.bean.BeanUtil;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.toolkit.UidGenerator;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.client.BaseDataClient;
import com.ticketflow.common.ApiResponse;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.dto.GetChannelDataByCodeDto;
import com.ticketflow.dto.UserAuthenticationDto;
import com.ticketflow.dto.UserGetAndTicketUserListDto;
import com.ticketflow.dto.UserIdDto;
import com.ticketflow.dto.UserLoginDto;
import com.ticketflow.dto.UserLogoutDto;
import com.ticketflow.dto.UserRegisterDto;
import com.ticketflow.dto.UserUpdateDto;
import com.ticketflow.dto.UserUpdateEmailDto;
import com.ticketflow.dto.UserUpdateMobileDto;
import com.ticketflow.dto.UserUpdatePasswordDto;
import com.ticketflow.entity.TicketUser;
import com.ticketflow.entity.User;
import com.ticketflow.entity.UserEmail;
import com.ticketflow.entity.UserMobile;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.BusinessStatus;
import com.ticketflow.enums.CompositeCheckType;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redisson.handler.BloomFilterHandler;
import com.ticketflow.composite.CompositeContainer;
import com.ticketflow.jwt.TokenUtil;
import com.ticketflow.mapper.TicketUserMapper;
import com.ticketflow.mapper.UserEmailMapper;
import com.ticketflow.mapper.UserMapper;
import com.ticketflow.mapper.UserMobileMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.redis.session.UserSessionStore;
import com.ticketflow.cache.LoginErrorCountOperate;
import com.ticketflow.redisson.servicelock.LockType;
import com.ticketflow.redisson.servicelock.annotion.ServiceLock;
import com.ticketflow.threadlocal.RequestIdentity;
import com.ticketflow.util.StringUtil;
import com.ticketflow.vo.GetChannelDataVo;
import com.ticketflow.vo.TicketUserVo;
import com.ticketflow.vo.UserGetAndTicketUserListVo;
import com.ticketflow.vo.UserLoginVo;
import com.ticketflow.vo.UserVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import static com.ticketflow.core.DistributedLockConstants.REGISTER_USER_LOCK;

/**
 * 用户服务核心逻辑。
 * 注册（组合验证链 → 分布式锁 → 雪花ID → 入库）、
 * 登录（JWT + Redis TTL，登出时删除缓存）、用户信息查询（直接查库）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserService {

    private final UserMapper userMapper;
    private final UserMobileMapper userMobileMapper;
    private final UserEmailMapper userEmailMapper;
    private final UidGenerator uidGenerator;
    private final RedisCache redisCache;
    /**
     * 会话读写器：登录写入带 HMAC 签名的会话，改密/换绑后立即失效会话。
     */
    private final UserSessionStore userSessionStore;
    private final TicketUserMapper ticketUserMapper;
    private final BloomFilterHandler bloomFilterHandler;
    private final CompositeContainer compositeContainer;
    private final BaseDataClient baseDataClient;
    private final LoginErrorCountOperate loginErrorCountOperate;
    /**
     * 验证码校验器（与注册共用同一套规则）。
     * <p>
     * 登录必须校验验证码：只靠"错误计数超阈值就拒"是失败后惩罚，
     * 挡不住撞库——攻击者换手机号继续试，每个号都没超过阈值，全程不需要人机校验。
     */
    private final CaptchaVerifier captchaVerifier;
    /**
     * 密码哈希器（BCrypt，自带随机盐）。注册/改密写哈希，登录用 matches 校验，
     * 数据库中不再出现明文密码。
     */
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @Value("${token.expire.time:40}")
    private Long tokenExpireTime;

    private static final Integer ERROR_COUNT_THRESHOLD = 5;

    /**
     * 登录失败计数窗口（秒）。与错误次数阈值配合，避免暴力破解。
     */
    private static final long LOGIN_ERROR_EXPIRE_SECONDS = 60L;

    /**
     * 用户注册。
     * <p>
     * 架构约束与跨分片一致性保障：
     * 1. 凭证占位先行（d_user_mobile）：手机号是用户注册与登录的唯一外部凭据，先插入手机映射表。
     *    若手机号已被占用（并发注册或布隆误判），直接由底层唯一键约束抛出异常，绝不污染 d_user 主表；
     * 2. 实体安全落库（d_user）：凭证占位成功后再写入用户实体主表；
     * 3. 显式逆向补偿清理：d_user（UID维度）与 d_user_mobile（手机维度）分片键不同，有 50% 概率跨越不同数据库连接。
     *    在 ShardingSphere LOCAL 事务下，若主表插入异常，除依赖 Spring 本地事务回滚外，
     *    在 catch 中显式对已插入的 userMobile 凭证执行物理补偿删除，彻底消除半成功孤儿数据；
     * 4. 成功后写布隆过滤器快速查重。
     */
    @Transactional(rollbackFor = Exception.class)
    @ServiceLock(lockType = LockType.Write, name = REGISTER_USER_LOCK, keys = {"#userRegisterDto.mobile"})
    public Boolean register(UserRegisterDto userRegisterDto) {
        compositeContainer.execute(CompositeCheckType.USER_REGISTER_CHECK.getValue(), userRegisterDto);
        log.info("注册手机号:{}", userRegisterDto.getMobile());

        // 预生成 UID 与映射表 ID
        Long userId = uidGenerator.getUid();
        Long userMobileId = uidGenerator.getUid();

        // 第一步：凭证占位先行（手机号映射表添加）
        UserMobile userMobile = new UserMobile();
        userMobile.setId(userMobileId);
        userMobile.setUserId(userId);
        userMobile.setMobile(userRegisterDto.getMobile());
        try {
            userMobileMapper.insert(userMobile);
        } catch (DuplicateKeyException duplicate) {
            // uk_user_mobile_mobile 挡住了并发注册同一手机号。
            // 前面的 doExist（布隆）是"快速失败"，它可能漏判（布隆本来就是允许假阴性的概率结构），
            // 唯一键是最终防线。这里必须转成业务码：裸的 DuplicateKeyException 会走到
            // DefaultExceptionHandler 变成"系统异常"，前端和用户都不知道是手机号已被注册。
            log.warn("并发注册同一手机号，唯一键拦截 mobile : {}", userRegisterDto.getMobile());
            throw new TicketFlowFrameException(BaseCode.USER_MOBILE_EXIST);
        }

        // 第二步：实体安全落库（用户主体表添加），带跨库逆向补偿兜底
        User user = new User();
        BeanUtil.copyProperties(userRegisterDto, user);
        // 密码哈希后入库，避免明文落库
        user.setPassword(passwordEncoder.encode(userRegisterDto.getPassword()));
        user.setId(userId);
        try {
            userMapper.insert(user);
        } catch (Exception e) {
            log.error("用户主表插入失败，触发手机凭证占位逆向补偿删除 mobile : {} userMobileId : {}",
                    userRegisterDto.getMobile(), userMobileId, e);
            try {
                userMobileMapper.deleteById(userMobileId);
            } catch (Exception ex) {
                log.error("手机凭证逆向补偿删除异常 userMobileId : {}", userMobileId, ex);
            }
            throw e;
        }

        // 第三步：布隆过滤器添加
        bloomFilterHandler.add(userMobile.getMobile());
        return true;
    }

    /**
     * 手机号占用检查（注册/换绑前的快速判重）。
     * <p>
     * <b>布隆只是加速器，权威判据是数据库</b>：布隆说"可能存在"时必须再查一次
     * {@code d_user_mobile}，只有库里真有这条映射才拒绝。
     * 这个顺序决定了布隆的假阳性（含换绑后残留的旧手机号）只会让请求多走一次
     * 查询，而不会把可用手机号误判成已占用。
     * <p>
     * 布隆说"不存在"就直接放行——那是有极小概率的假阴性，由
     * {@code uk_user_mobile_mobile} 唯一键兜底（并发/漏判时由数据库给出最终答案）。
     */
    public void doExist(String mobile) {
        if (!bloomFilterHandler.contains(mobile)) {
            return;
        }
        UserMobile userMobile = userMobileMapper.selectOne(Wrappers.lambdaQuery(UserMobile.class)
                .eq(UserMobile::getMobile, mobile));
        if (Objects.nonNull(userMobile)) {
            throw new TicketFlowFrameException(BaseCode.USER_MOBILE_EXIST);
        }
    }

    /**
     * 登录
     *
     * @param userLoginDto 登录入参
     * @return 用户信息
     *
     */
    public UserLoginVo login(UserLoginDto userLoginDto) {
        UserLoginVo userLoginVo = new UserLoginVo();
        String code = userLoginDto.getCode();
        String mobile = userLoginDto.getMobile();
        String email = userLoginDto.getEmail();
        String password = userLoginDto.getPassword();
        //如果手机号和邮箱同时不存在，那么直接抛出异常
        if (StringUtil.isEmpty(mobile) && StringUtil.isEmpty(email)) {
            throw new TicketFlowFrameException(BaseCode.USER_MOBILE_AND_EMAIL_NOT_EXIST);
        }
        // 验证码校验放在查库之前：它是"人机"这一层，必须在任何"这个号存不存在"的信息
        // 泄漏之前完成。是否需要验证由服务端判定（ticketflow.captcha.always-verify 默认 1 表示强制），
        // 客户端无法用一个请求参数跳过它。
        captchaVerifier.verify(userLoginDto.getCaptchaId(), userLoginDto.getCaptchaVerification());
        Long userId;
        // 手机号登录分支：先检查 Redis 错误计数（超过 5 次则拒绝），查 UserMobile 表获取 userId
        if (StringUtil.isNotEmpty(mobile)) {
            // Redis 错误次数使用 1 分钟 TTL，每次失败 incr 1，超阈值拦截暴力登录
            String errorCountStr =
                    redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.LOGIN_USER_MOBILE_ERROR, mobile), String.class);
            //如果达到限制的阈值则不再往下执行
            if (StringUtil.isNotEmpty(errorCountStr) && Integer.parseInt(errorCountStr) >= ERROR_COUNT_THRESHOLD) {
                throw new TicketFlowFrameException(BaseCode.MOBILE_ERROR_COUNT_TOO_MANY);
            }
            //如果手机号存在，则用手机号查询用户id
            LambdaQueryWrapper<UserMobile> queryWrapper = Wrappers.lambdaQuery(UserMobile.class)
                    .eq(UserMobile::getMobile, mobile);
            UserMobile userMobile = userMobileMapper.selectOne(queryWrapper);
            if (Objects.isNull(userMobile)) {
                // 手机号不存在时记录一次错误计数，防止攻击者枚举试探手机号是否注册
                recordLoginError(mobile, null);
                throw new TicketFlowFrameException(BaseCode.USER_MOBILE_EMPTY);
            }
            userId = userMobile.getUserId();
        } else {
            // 邮箱登录分支：逻辑与手机号对称，使用独立的 Redis key（LOGIN_USER_EMAIL_ERROR）
            String errorCountStr =
                    redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.LOGIN_USER_EMAIL_ERROR, email), String.class);
            if (StringUtil.isNotEmpty(errorCountStr) && Integer.parseInt(errorCountStr) >= ERROR_COUNT_THRESHOLD) {
                throw new TicketFlowFrameException(BaseCode.EMAIL_ERROR_COUNT_TOO_MANY);
            }
            LambdaQueryWrapper<UserEmail> queryWrapper = Wrappers.lambdaQuery(UserEmail.class)
                    .eq(UserEmail::getEmail, email);
            UserEmail userEmail = userEmailMapper.selectOne(queryWrapper);
            if (Objects.isNull(userEmail)) {
                recordLoginError(null, email);
                throw new TicketFlowFrameException(BaseCode.USER_EMAIL_NOT_EXIST);
            }
            userId = userEmail.getUserId();
        }
        // 密码验证：先按 userId 取用户，再用 BCrypt matches 校验哈希，避免以明文条件比对
        User user = userMapper.selectById(userId);
        if (Objects.isNull(user) || !passwordEncoder.matches(password, user.getPassword())) {
            // 密码错误也必须累计失败次数，否则攻击者可对已存在的手机号/邮箱无限暴力破解
            recordLoginError(mobile, email);
            throw new TicketFlowFrameException(BaseCode.NAME_PASSWORD_ERROR);
        }
        // 登录成功必须清零失败计数：否则前 4 次输错、成功登录、再错 1 次就会被锁到 TTL 到期，
        // 对"密码记错一两次"的正常用户是误伤，对攻击者反而是"打 4 次、猜 1 次"的绕过窗口。
        clearLoginError(mobile, email);
        // 登录成功：写入 Redis session（含 TTL 过期自动登出），生成 JWT token
        // 脱敏副本写入 Redis，清空密码哈希，避免缓存层敏感凭据暴露
        User sessionUser = new User();
        BeanUtil.copyProperties(user, sessionUser);
        sessionUser.setPassword(null);
        userSessionStore.save(code, user.getId(), sessionUser, tokenExpireTime, TimeUnit.MINUTES);
        userLoginVo.setUserId(userId);
        //生成token
        userLoginVo.setToken(createToken(user.getId(), getChannelDataByCode(code).getTokenSecret()));
        return userLoginVo;
    }

    private GetChannelDataVo getChannelDataByRedis(String code) {
        return redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.CHANNEL_DATA, code), GetChannelDataVo.class);
    }

    private GetChannelDataVo getChannelDataByClient(String code) {
        GetChannelDataByCodeDto getChannelDataByCodeDto = new GetChannelDataByCodeDto();
        getChannelDataByCodeDto.setCode(code);
        // 生成 JWT 需要渠道 tokenSecret，该密钥不再由公开接口下发，
        // 改走内部接口 /channel/data/getSecretByCode（内部令牌保护）。
        ApiResponse<GetChannelDataVo> getChannelDataApiResponse = baseDataClient.getSecretByCode(getChannelDataByCodeDto);
        if (Objects.equals(getChannelDataApiResponse.getCode(), BaseCode.SUCCESS.getCode())) {
            return getChannelDataApiResponse.getData();
        }
        throw new TicketFlowFrameException(BaseCode.CHANNEL_DATA_NOT_EXIST);
    }

    /**
     * 记录一次登录失败（原子 INCR + 首次设置 EXPIRE），用于暴力破解防护。
     * 手机号/邮箱二选一，二者存在时各自累计。
     */
    /**
     * 登录成功后清零该账号维度的失败计数。
     */
    private void clearLoginError(String mobile, String email) {
        try {
            if (StringUtil.isNotEmpty(mobile)) {
                redisCache.del(RedisKeyBuild.createRedisKey(RedisKeyManage.LOGIN_USER_MOBILE_ERROR, mobile));
            }
            if (StringUtil.isNotEmpty(email)) {
                redisCache.del(RedisKeyBuild.createRedisKey(RedisKeyManage.LOGIN_USER_EMAIL_ERROR, email));
            }
        } catch (Exception e) {
            log.warn("清零登录失败计数失败 mobile : {} email : {}", mobile, email, e);
        }
    }

    private void recordLoginError(String mobile, String email) {
        if (StringUtil.isNotEmpty(mobile)) {
            loginErrorCountOperate.loginErrorCount(
                    RedisKeyBuild.createRedisKey(RedisKeyManage.LOGIN_USER_MOBILE_ERROR, mobile),
                    LOGIN_ERROR_EXPIRE_SECONDS);
        }
        if (StringUtil.isNotEmpty(email)) {
            loginErrorCountOperate.loginErrorCount(
                    RedisKeyBuild.createRedisKey(RedisKeyManage.LOGIN_USER_EMAIL_ERROR, email),
                    LOGIN_ERROR_EXPIRE_SECONDS);
        }
    }

    public String createToken(Long userId, String tokenSecret) {
        Map<String, Object> map = new HashMap<>(4);
        map.put("userId", userId);
        return TokenUtil.createToken(String.valueOf(uidGenerator.getUid()), JSON.toJSONString(map), tokenExpireTime * 60 * 1000, tokenSecret);
    }

    public Boolean logout(UserLogoutDto userLogoutDto) {
        String userStr = TokenUtil.parseToken(userLogoutDto.getToken(), getChannelDataByCode(userLogoutDto.getCode())
                .getTokenSecret());
        if (StringUtil.isEmpty(userStr)) {
            throw new TicketFlowFrameException(BaseCode.USER_EMPTY);
        }
        String userId = JSONObject.parseObject(userStr).getString("userId");
        if (StringUtil.isNotEmpty(userId)) {
            userSessionStore.invalidate(userLogoutDto.getCode(), Long.valueOf(userId));
        }
        return true;
    }

    public GetChannelDataVo getChannelDataByCode(String code) {
        GetChannelDataVo channelDataVo = getChannelDataByRedis(code);
        if (Objects.nonNull(channelDataVo)) {
            return channelDataVo;
        }
        channelDataVo = getChannelDataByClient(code);
        // 回填：网关侧同类方法一直有回填，这里没有的话每次登录/登出都要多打一次 base-data。
        // TTL 取短（5 分钟）：渠道密钥轮换后能较快生效，同时挡住登录高峰的同步 Feign。
        if (Objects.nonNull(channelDataVo)) {
            try {
                redisCache.set(RedisKeyBuild.createRedisKey(RedisKeyManage.CHANNEL_DATA, code),
                        channelDataVo, 5, TimeUnit.MINUTES);
            } catch (Exception e) {
                log.warn("回填渠道数据缓存失败 code : {}", code, e);
            }
        }
        return channelDataVo;
    }

    /**
     * 修改普通资料（昵称/性别）。
     * <p>
     * 显式白名单赋值，不用 {@code copyProperties}：DTO 一旦被加字段（历史上就加过 mobile /
     * relName / idNumber），copyProperties 会把它悄悄变成可写字段，绕过手机号换绑与实名的全部校验。
     */
    @Transactional(rollbackFor = Exception.class)
    public void update(UserUpdateDto userUpdateDto) {
        User user = userMapper.selectById(userUpdateDto.getId());
        if (Objects.isNull(user)) {
            throw new TicketFlowFrameException(BaseCode.USER_EMPTY);
        }
        User updateUser = new User();
        updateUser.setId(user.getId());
        updateUser.setName(userUpdateDto.getName());
        updateUser.setGender(userUpdateDto.getGender());
        userMapper.updateById(updateUser);
    }

    @Transactional(rollbackFor = Exception.class)
    public void updatePassword(UserUpdatePasswordDto userUpdatePasswordDto) {
        User user = userMapper.selectById(userUpdatePasswordDto.getId());
        if (Objects.isNull(user)) {
            throw new TicketFlowFrameException(BaseCode.USER_EMPTY);
        }
        // 改密必须先校验原密码：只凭 token 就能改密等于 token 泄漏即账号被永久接管
        if (!passwordEncoder.matches(userUpdatePasswordDto.getOldPassword(), user.getPassword())) {
            throw new TicketFlowFrameException(BaseCode.NAME_PASSWORD_ERROR);
        }
        User updateUser = new User();
        BeanUtil.copyProperties(userUpdatePasswordDto, updateUser);
        // 改密同样哈希后入库
        updateUser.setPassword(passwordEncoder.encode(userUpdatePasswordDto.getPassword()));
        userMapper.updateById(updateUser);
        // 改密后旧 token 立即失效，避免泄漏的 token 在有效期内继续可用
        invalidateSession(user.getId());
    }

    @Transactional(rollbackFor = Exception.class)
    @ServiceLock(lockType = LockType.Write, name = REGISTER_USER_LOCK, keys = {"#userUpdateEmailDto.email"})
    public void updateEmail(UserUpdateEmailDto userUpdateEmailDto) {
        User user = userMapper.selectById(userUpdateEmailDto.getId());
        if (Objects.isNull(user)) {
            throw new TicketFlowFrameException(BaseCode.USER_EMPTY);
        }
        String oldEmail = user.getEmail();
        String newEmail = userUpdateEmailDto.getEmail();
        if (StringUtil.isEmpty(newEmail)) {
            throw new TicketFlowFrameException(BaseCode.USER_EMAIL_NOT_EXIST);
        }
        if (Objects.equals(oldEmail, newEmail)) {
            log.info("换绑邮箱与原邮箱一致 userId : {} email : {}", user.getId(), newEmail);
            return;
        }

        // 第一步：前置判重，若新邮箱已被其他用户绑定直接拒绝
        UserEmail existUserEmail = userEmailMapper.selectOne(Wrappers.lambdaQuery(UserEmail.class).eq(UserEmail::getEmail, newEmail));
        if (Objects.nonNull(existUserEmail)) {
            throw new TicketFlowFrameException(BaseCode.USER_EMAIL_EXIST);
        }

        // 第二步：凭证占位先行，先向 d_user_email 插入新凭证
        Long newUserEmailId = uidGenerator.getUid();
        UserEmail newUserEmail = new UserEmail();
        newUserEmail.setId(newUserEmailId);
        newUserEmail.setUserId(user.getId());
        newUserEmail.setEmail(newEmail);
        try {
            userEmailMapper.insert(newUserEmail);
        } catch (DuplicateKeyException duplicate) {
            // 前面的 selectOne 判重与这次 insert 之间存在竞态（两人同时换绑到同一邮箱）。
            // 唯一键是最终防线，这里转成可操作提示而不是裸异常。
            log.warn("并发换绑同一邮箱，唯一键拦截 email : {}", newEmail);
            throw new TicketFlowFrameException(BaseCode.USER_EMAIL_EXIST);
        }

        // 第三步：实体主表更新，带跨分片逆向补偿兜底
        User updateUser = new User();
        BeanUtil.copyProperties(userUpdateEmailDto, updateUser);
        updateUser.setEmailStatus(BusinessStatus.YES.getCode());
        try {
            userMapper.updateById(updateUser);
        } catch (Exception e) {
            log.error("换绑邮箱用户主表更新失败，触发新邮箱凭证逆向补偿删除 email : {} userEmailId : {}",
                    newEmail, newUserEmailId, e);
            try {
                userEmailMapper.deleteById(newUserEmailId);
            } catch (Exception ex) {
                log.error("新邮箱凭证逆向补偿删除异常 userEmailId : {}", newUserEmailId, ex);
            }
            throw e;
        }

        // 第四步：主表更新成功后，安全删除旧邮箱映射
        if (StringUtil.isNotEmpty(oldEmail)) {
            userEmailMapper.delete(Wrappers.lambdaQuery(UserEmail.class).eq(UserEmail::getEmail, oldEmail));
        }

        // 第五步：登录凭证（邮箱）变更后强制注销会话重新登录
        invalidateSession(user.getId());
    }

    @Transactional(rollbackFor = Exception.class)
    @ServiceLock(lockType = LockType.Write, name = REGISTER_USER_LOCK, keys = {"#userUpdateMobileDto.mobile"})
    public void updateMobile(UserUpdateMobileDto userUpdateMobileDto) {
        User user = userMapper.selectById(userUpdateMobileDto.getId());
        if (Objects.isNull(user)) {
            throw new TicketFlowFrameException(BaseCode.USER_EMPTY);
        }
        String oldMobile = user.getMobile();
        String newMobile = userUpdateMobileDto.getMobile();
        if (StringUtil.isEmpty(newMobile)) {
            throw new TicketFlowFrameException(BaseCode.USER_MOBILE_EMPTY);
        }
        if (Objects.equals(oldMobile, newMobile)) {
            log.info("换绑手机号与原手机号一致 userId : {} mobile : {}", user.getId(), newMobile);
            return;
        }

        // 第一步：前置判重（布隆 + 映射表），若已被占用直接拒绝，绝不破坏现有账号
        doExist(newMobile);

        // 第二步：凭证占位先行，先向 d_user_mobile 插入新凭证
        Long newUserMobileId = uidGenerator.getUid();
        UserMobile newUserMobile = new UserMobile();
        newUserMobile.setId(newUserMobileId);
        newUserMobile.setUserId(user.getId());
        newUserMobile.setMobile(newMobile);
        try {
            userMobileMapper.insert(newUserMobile);
        } catch (DuplicateKeyException duplicate) {
            log.warn("并发换绑同一手机号，唯一键拦截 mobile : {}", newMobile);
            throw new TicketFlowFrameException(BaseCode.USER_MOBILE_EXIST);
        }

        // 第三步：实体主表更新，带跨分片逆向补偿兜底
        User updateUser = new User();
        BeanUtil.copyProperties(userUpdateMobileDto, updateUser);
        try {
            userMapper.updateById(updateUser);
        } catch (Exception e) {
            log.error("换绑手机用户主表更新失败，触发新手机凭证逆向补偿删除 mobile : {} userMobileId : {}",
                    newMobile, newUserMobileId, e);
            try {
                userMobileMapper.deleteById(newUserMobileId);
            } catch (Exception ex) {
                log.error("新手机凭证逆向补偿删除异常 userMobileId : {}", newUserMobileId, ex);
            }
            throw e;
        }

        // 第四步：主表更新成功后，安全删除旧手机映射
        if (StringUtil.isNotEmpty(oldMobile)) {
            userMobileMapper.delete(Wrappers.lambdaQuery(UserMobile.class).eq(UserMobile::getMobile, oldMobile));
        }

        // 第五步：新手机号加入布隆过滤器，注销会话强制重新登录。
        //
        // 旧号仍留在布隆里，这是**可接受**的：Redisson 的 RBloomFilter 没有删除 API
        // （3.52 的接口只有 add/contains/tryInit/count），而布隆本身允许假阳性。
        // 关键是 doExist 的判据是「布隆说可能存在 → 再查一次库 → 库里真有才拒绝」，
        // 所以残留的旧号只会让这条走一次慢路径（多一次 select），不会给出错误答案。
        bloomFilterHandler.add(newMobile);
        invalidateSession(user.getId());
    }

    /**
     * 使当前登录会话立即失效（改密/换绑手机/换绑邮箱后调用）。
     * <p>
     * 会话 key 由网关透传的 code + userId 组成，code 缺失说明不是网关链路（或本地直连调试），
     * 此时无法定位 key，只记录告警，不影响主流程。
     */
    private void invalidateSession(Long userId) {
        String code = RequestIdentity.getCode();
        if (StringUtil.isEmpty(code)) {
            log.warn("会话失效跳过：请求未携带渠道 code, userId={}", userId);
            return;
        }
        userSessionStore.invalidate(code, userId);
    }

    /**
     * 实名信息补录：只允许提交一次，已认证用户直接拒绝，保证身份信息不可被覆盖。
     */
    @Transactional(rollbackFor = Exception.class)
    public void authentication(UserAuthenticationDto userAuthenticationDto) {
        User user = userMapper.selectById(userAuthenticationDto.getId());
        if (Objects.isNull(user)) {
            throw new TicketFlowFrameException(BaseCode.USER_EMPTY);
        }
        if (Objects.equals(user.getRelAuthenticationStatus(), BusinessStatus.YES.getCode())) {
            throw new TicketFlowFrameException(BaseCode.USER_AUTHENTICATION);
        }
        User updateUser = new User();
        updateUser.setId(user.getId());
        updateUser.setRelName(userAuthenticationDto.getRelName());
        updateUser.setIdNumber(userAuthenticationDto.getIdNumber());
        updateUser.setRelAuthenticationStatus(BusinessStatus.YES.getCode());
        userMapper.updateById(updateUser);
    }

    public UserVo getById(UserIdDto userIdDto) {
        User user = userMapper.selectById(userIdDto.getId());
        if (Objects.isNull(user)) {
            throw new TicketFlowFrameException(BaseCode.USER_EMPTY);
        }
        UserVo userVo = new UserVo();
        BeanUtil.copyProperties(user, userVo);
        return userVo;
    }

    public UserGetAndTicketUserListVo getUserAndTicketUserList(final UserGetAndTicketUserListDto userGetAndTicketUserListDto) {
        UserIdDto userIdDto = new UserIdDto();
        userIdDto.setId(userGetAndTicketUserListDto.getUserId());
        UserVo userVo = getById(userIdDto);

        LambdaQueryWrapper<TicketUser> ticketUserLambdaQueryWrapper = Wrappers.lambdaQuery(TicketUser.class)
                .eq(TicketUser::getUserId, userGetAndTicketUserListDto.getUserId());
        List<TicketUser> ticketUserList = ticketUserMapper.selectList(ticketUserLambdaQueryWrapper);
        List<TicketUserVo> ticketUserVoList = BeanUtil.copyToList(ticketUserList, TicketUserVo.class);

        UserGetAndTicketUserListVo userGetAndTicketUserListVo = new UserGetAndTicketUserListVo();
        userGetAndTicketUserListVo.setUserVo(userVo);
        userGetAndTicketUserListVo.setTicketUserVoList(ticketUserVoList);
        return userGetAndTicketUserListVo;
    }

    /** 布隆过滤器初始化分页大小。 */
    public static final int BLOOM_FILTER_PAGE_SIZE = 1000;

    /**
     * 按 id 键集分页拉取用户（布隆过滤器初始化专用）。
     * 用 {@code id > lastId ... limit size} 而不是一次性 selectList，
     * 避免全表加载到内存（用户量增长后尤其明显）。
     *
     * @param lastId 上一页最后一个用户 id（首页传 null）
     * @param size   每页大小
     * @return 本页用户列表（按 id 升序）
     */
    public List<User> selectUserBatch(Long lastId, int size) {
        QueryWrapper<User> queryWrapper = Wrappers.query();
        if (Objects.nonNull(lastId)) {
            queryWrapper.gt("id", lastId);
        }
        queryWrapper.orderByAsc("id").last("limit " + size);
        return userMapper.selectList(queryWrapper);
    }
}