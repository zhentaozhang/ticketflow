package com.ticketflow.user.service;


import cn.hutool.core.bean.BeanUtil;
import lombok.RequiredArgsConstructor;
import com.ticketflow.idgenerator.UidGenerator;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.contract.dto.TicketUserDto;
import com.ticketflow.contract.dto.TicketUserIdDto;
import com.ticketflow.contract.dto.TicketUserListDto;
import com.ticketflow.user.entity.TicketUser;
import com.ticketflow.user.entity.User;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.user.mapper.TicketUserMapper;
import com.ticketflow.user.mapper.UserMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.contract.vo.TicketUserVo;
import com.ticketflow.constant.Constant;
import com.ticketflow.threadlocal.BaseParameterHolder;
import com.ticketflow.threadlocal.RequestIdentity;
import com.ticketflow.util.StringUtil;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

/**
 * 购票人（常用联系人）管理服务。
 *
 * 每个用户可维护多个购票人信息，
 * 支持增删改查，购票时从常用列表选择
 */
@Service
@RequiredArgsConstructor
public class TicketUserService {
    
    private final TicketUserMapper ticketUserMapper;
    private final UserMapper userMapper;
    private final UidGenerator uidGenerator;
    private final RedisCache redisCache;
    /**
     * 解析当前请求的登录用户 id：上下文优先，只有内部调用（无网关身份）才回退到入参。
     */
    private Long resolveCurrentUserId(final Long fallbackUserId) {
        return RequestIdentity.resolveUserId(fallbackUserId, BaseCode.TICKET_USER_NO_AUTH);
    }

    public List<TicketUserVo> list(TicketUserListDto ticketUserListDto) {
        // 购票人列表含姓名、证件号等个人信息，必须以网关注入的身份为准：
        // 直接信任请求体里的 userId 等于「改一个数字就能看别人的常用联系人」。
        Long userId = resolveCurrentUserId(ticketUserListDto.getUserId());
        return redisCache.getValueIsList(
                RedisKeyBuild.createRedisKey(RedisKeyManage.TICKET_USER_LIST, userId),
                TicketUserVo.class,
                () -> {
                    LambdaQueryWrapper<TicketUser> ticketUserLambdaQueryWrapper = Wrappers.lambdaQuery(TicketUser.class)
                            .eq(TicketUser::getUserId, userId);
                    List<TicketUser> ticketUsers = ticketUserMapper.selectList(ticketUserLambdaQueryWrapper);
                    return BeanUtil.copyToList(ticketUsers, TicketUserVo.class);
                },
                7,
                java.util.concurrent.TimeUnit.DAYS
        );
    }
    
    @Transactional(rollbackFor = Exception.class)
    public void add(TicketUserDto ticketUserDto) {
        // 归属同样以网关注入的身份为准，避免把购票人挂到别人账号下（写入越权）
        Long userId = resolveCurrentUserId(ticketUserDto.getUserId());
        ticketUserDto.setUserId(userId);
        User user = userMapper.selectById(userId);
        if (Objects.isNull(user)) {
            throw new TicketFlowFrameException(BaseCode.USER_EMPTY);
        }
        LambdaQueryWrapper<TicketUser> ticketUserLambdaQueryWrapper = Wrappers.lambdaQuery(TicketUser.class)
                .eq(TicketUser::getUserId, userId)
                .eq(TicketUser::getIdType, ticketUserDto.getIdType())
                .eq(TicketUser::getIdNumber, ticketUserDto.getIdNumber());
        TicketUser ticketUser = ticketUserMapper.selectOne(ticketUserLambdaQueryWrapper);
        if (Objects.nonNull(ticketUser)) {
            throw new TicketFlowFrameException(BaseCode.TICKET_USER_EXIST);
        }
        TicketUser addTicketUser = new TicketUser();
        BeanUtil.copyProperties(ticketUserDto,addTicketUser);
        addTicketUser.setId(uidGenerator.getUid());
        ticketUserMapper.insert(addTicketUser);
        delTicketUserVoListCache(String.valueOf(ticketUserDto.getUserId()));
    }
    @Transactional(rollbackFor = Exception.class)
    public void delete(TicketUserIdDto ticketUserIdDto) {
        TicketUser ticketUser = ticketUserMapper.selectById(ticketUserIdDto.getId());
        if (Objects.isNull(ticketUser)) {
            throw new TicketFlowFrameException(BaseCode.TICKET_USER_EMPTY);
        }
        // 有网关身份时校验归属，内部无身份调用跳过
        String currentUserId = BaseParameterHolder.getParameter(Constant.USER_ID);
        if (StringUtil.isNotEmpty(currentUserId)
                && !String.valueOf(ticketUser.getUserId()).equals(currentUserId)) {
            throw new TicketFlowFrameException(BaseCode.TICKET_USER_NO_AUTH);
        }
        LambdaQueryWrapper<TicketUser> deleteWrapper = Wrappers.lambdaQuery(TicketUser.class)
                .eq(TicketUser::getId, ticketUserIdDto.getId())
                .eq(TicketUser::getUserId, ticketUser.getUserId());
        ticketUserMapper.delete(deleteWrapper);
        delTicketUserVoListCache(String.valueOf(ticketUser.getUserId()));
    }
    
    public void delTicketUserVoListCache(String userId){
        redisCache.del(RedisKeyBuild.createRedisKey(RedisKeyManage.TICKET_USER_LIST, userId));
    }
}
