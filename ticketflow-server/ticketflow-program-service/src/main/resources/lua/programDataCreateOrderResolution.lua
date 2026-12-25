--- programDataCreateOrderResolution.lua — 创建订单时的座位锁定 + 余票扣减
--- 核心：先完成全部校验，再执行实际扣减，保证座位与余票操作原子执行。
---
--- KEYS[1]: type（恒为 1，用户选座）
--- KEYS[2]: 未售座位 hash key
--- KEYS[3]: 已锁座位 hash key
--- KEYS[4]: 节目 id
--- KEYS[5]: 记录 hash key
--- KEYS[6]: 记录标识
--- KEYS[7]: 记录类型
--- KEYS[8]: 单账号限购 key
--- KEYS[9]: 锁座归属 hash key 模板
---
--- ARGV[1]: 票档列表 JSON
--- ARGV[2]: 座位数据 JSON
--- ARGV[3]: 购票人 id 列表 JSON
--- ARGV[4]: 单账号限购数量（0 表示不限购）
--- ARGV[5]: 本次购买数量（用于累加单账号购买数）
--- ARGV[6]: 座位/余票 hash 的有效期（秒），仅在新建 key 时补设
--- ARGV[7]: 流水 hash 的有效期（秒），仅在新建 key 时补设
--- ARGV[8]: orderNumber（锁座归属）
--- ARGV[9]: 座位图版本号 key（选座页 If-None-Match 增量拉取用，可空）
--- ARGV[10]: userId（写入流水，供孤儿锁座回收按用户反查订单；可空）
---
--- 错误码：
--- 码值与 Java 侧 {@code com.ticketflow.enums.BaseCode} 一一对应（MMCCNN 结构码）：
--- 300203 SEAT_NOT_EXIST                 — 座位不存在
--- 300301 SEAT_LOCK                      — 座位已锁定
--- 300302 SEAT_SOLD                      — 座位已售出
--- 300103 PRICE_ERROR                    — 价格不一致
--- 300204 TICKET_CATEGORY_NOT_EXIST      — 票档不存在
--- 300307 TICKET_REMAIN_NUMBER_NOT_SUFFICIENT — 余票不足
--- 300308 SEAT_DUPLICATE                 — 请求内重复座位
--- 300502 PER_ACCOUNT_PURCHASE_COUNT_OVER_LIMIT — 账户限购超限
--- 300602 CACHE_NOT_READY                — 座位/余票缓存整段缺失（重建窗口）
--- 300101 TICKET_COUNT_NOT_EXIST         — 票数非法（<=0 或类型不符）
--- 400703 ORDER_LOCK_STATE_CONFLICT      — orderNumber 缺失/锁座状态冲突
--- <b>注意</b>：本表由 BaseCodeContractTest 机检，改码值必须同步改这里。
--- 0     — 成功
---
--- 执行流程：
--- 1. 校验票档与余票
--- 2. 校验座位与价格
--- 3. 构建流水记录
--- 4. 扣减余票
--- 5. 将座位从未售迁移到锁定
--- 6. 写入流水
--- 7. 返回锁定后的座位

local type = tonumber(KEYS[1])
local placeholder_seat_no_sold_hash_key = KEYS[2]
local placeholder_seat_lock_hash_key = KEYS[3]
local program_id = KEYS[4]
local record_hash_key = KEYS[5]
local identifier_id = KEYS[6]
local record_type = KEYS[7]
local account_order_count_key = KEYS[8]
local owner_key_template = KEYS[9]

-- 解析请求参数。
local ticket_count_list = cjson.decode(ARGV[1])
local ticket_user_id_list = cjson.decode(ARGV[3])
local per_account_limit = ARGV[4] and tonumber(ARGV[4]) or 0
local current_purchase_count = ARGV[5] and tonumber(ARGV[5]) or 0
local order_number = ARGV[8]
local seat_version_key = ARGV[9]
local record_user_id = ARGV[10]
-- 位图主链路（权威座位状态）：avail_bm / sold_bm / 票档 owner 归属 key 模板
local avail_bm_template = ARGV[11]
local sold_bm_template = ARGV[12]
local owner_cat_template = ARGV[13]
local bitset_enabled = avail_bm_template ~= nil and avail_bm_template ~= ''
	and sold_bm_template ~= nil and sold_bm_template ~= '' and avail_bm_template ~= 'null' 

-- 位图自动连座分配：按物理连续段扫描 avail_bm，Tier0 恰好填满 > Tier1 防孤座 > Tier2 兜底
local function getbit_raw(raw, idx)
	local byte_index = math.floor(idx / 8) + 1
	local bit_pos = 7 - (idx % 8)
	if #raw < byte_index then return 0 end
	local b = string.byte(raw, byte_index)
	return math.floor(b / (2 ^ bit_pos)) % 2
end

local function parse_segments(desc)
	local segments = {}
	local sep = string.find(desc, '|', 1, true)
	if not sep then return segments end
	local text = string.sub(desc, sep + 1)
	for seg in string.gmatch(text, '([^,]+)') do
		local s, l = string.match(seg, '^(%d+):(%d+)$')
		if s and l then
			table.insert(segments, { startBit = tonumber(s), length = tonumber(l) })
		end
	end
	return segments
end

local function scan_auto_indices(raw, descriptor, need_count, order_number)
	local segments = parse_segments(descriptor)
	if #segments == 0 then return nil end
	local tail = tonumber(string.sub(order_number, -6)) or 0
	local start_seg = (tail % #segments) + 1
	local tier0, tier1, tier2 = nil, nil, nil
	for offset = 0, #segments - 1 do
		local seg = segments[((start_seg - 1 + offset) % #segments) + 1]
		local run_start = -1
		local run_len = 0
		for i = seg.startBit, seg.startBit + seg.length do
			local is_free = false
			if i < seg.startBit + seg.length then
				is_free = getbit_raw(raw, i) == 1
			end
			if is_free then
				if run_start < 0 then run_start = i end
				run_len = run_len + 1
			else
				if run_len >= need_count then
					if run_len == need_count and not tier0 then
						tier0 = { startIdx = run_start }
					elseif run_len >= need_count + 2 and not tier1 then
						tier1 = { startIdx = run_start }
					elseif run_len == need_count + 1 and not tier2 then
						tier2 = { startIdx = run_start }
					end
				end
				run_start = -1
				run_len = 0
			end
		end
		if tier0 then break end
	end
	local chosen = tier0 or tier1 or tier2
	if not chosen then return nil end
	local picked = {}
	for i = 0, need_count - 1 do
		picked[chosen.startIdx + i] = true
	end
	return picked
end

if not order_number or order_number == '' or order_number == 'null' then
	return string.format('{"%s": %d}', 'code', 400703)
end

-- 入参断言（脚本层自保）：Java 侧恒传 1，但脚本不能假设调用方永远正确。
-- type != 1 时旧实现会跳过全部校验、直接执行第四/五阶段的扣减与迁座 —— 等于无校验扣库存。
if type ~= 1 then
	return string.format('{"%s": %d}', 'code', 300101)
end

-- 按票档聚合：同一票档在请求里出现多次时，先合并数量再校验/扣减。
-- 旧实现直接遍历原始列表：重复票档会被扣两次库存，并在流水里生成两条同票档记录、
-- 每条记录里挂同一批座位（N×N 重复），对账时座位集合与实际锁定集合对不上。
do
	local aggregated = {}
	local order = {}
	for _, ticket_count in ipairs(ticket_count_list) do
		local category_key = tostring(ticket_count.ticketCategoryId)
		if not aggregated[category_key] then
			aggregated[category_key] = {
				programTicketRemainNumberHashKey = ticket_count.programTicketRemainNumberHashKey,
				ticketCategoryId = ticket_count.ticketCategoryId,
				ticketCount = 0
			}
			table.insert(order, category_key)
		end
		aggregated[category_key].ticketCount =
			aggregated[category_key].ticketCount + ticket_count.ticketCount
	end
	ticket_count_list = {}
	for _, category_key in ipairs(order) do
		table.insert(ticket_count_list, aggregated[category_key])
	end
end

-- 派生 hash 的有效期（秒）。缺省取安全下限：座位/余票 30 分钟，流水 7 天。
-- 这里唯一的职责是「新建 key 时补设期」，已有 TTL 一律不延长。
local cache_expire_seconds = ARGV[6] and tonumber(ARGV[6]) or 0
local record_expire_seconds = ARGV[7] and tonumber(ARGV[7]) or 0
if (not cache_expire_seconds or cache_expire_seconds <= 0) then
	cache_expire_seconds = 1800
end
if (not record_expire_seconds or record_expire_seconds <= 0) then
	record_expire_seconds = 604800
end

-- 未售/锁定/已售三个座位 hash 与余票 hash 都是派生数据：
-- 座位从一个集合整体 HDEL 后 key 会消失，随后的 HMSET/HINCRBY 重建出来的 key 没有 TTL，
-- 不加设期就会永久驻留。每个写点补一次设期，让重建出来的 key 也能自愈过期。
local function apply_expire_if_absent(hash_key, expire_seconds)
	if (redis.call('ttl', hash_key) < 0) then
		redis.call('expire', hash_key, expire_seconds)
	end
end

-- 保存最终可以购买的座位，同时构建票档和座位的变更记录。
local purchase_seat_list = {}
local ticket_category_record_list = {}

-- 按票档记录本次涉及的三区 hash key（key 由调用方拼好，避免在脚本里重复 format）。
-- 必须声明在 if (type == 1) 之外：第五阶段的 HDEL/HMSET 要用到它们，而 Lua 的 local
-- 作用域只到所在的 if/do 块——写在块内、在块外读取会拿到 nil，表现为「余票已扣、
-- 座位未迁移」后 redis.call('hdel', nil, ...) 抛错，订单侧看到的是建单失败。
local no_sold_hash_by_category = {}
local lock_hash_by_category = {}

-- 请求内座位去重：同一座位出现两次会被计成两张票，流水里也会出现两条相同座位记录。
local seen_seat_ids = {}

-- 用于校验请求价格不能高于 Redis 中的真实座位价格。
local total_seat_dto_price = 0
local total_seat_vo_price = 0

-- 本脚本把座位从未售区移入锁定区，写入座位 JSON 的 sellStatus 即为「锁定」。
-- 注意：这里用的是 SellStatus 的编号（1未售卖 2锁定 3已售卖），
-- 与 d_order_lock_record.lock_status（OrderLockStatus，11/12/13）不是同一个概念。
local target_sell_status = 2

-- 第一阶段：校验票档和余票，以及单账号限购。
-- 这里只做校验，不立即扣库存，避免前面校验失败后产生数据变化。
if (type == 1) then
	if (per_account_limit > 0 and account_order_count_key and account_order_count_key ~= "#") then
		local history_count_str = redis.call('get', account_order_count_key)
		if not history_count_str then
			-- 限购计数缺失不能降级为“0 历史订单”，否则缓存抖动会绕过限购。
			return string.format('{"%s": %d}', 'code', 300602)
		end
		local history_count = tonumber(history_count_str)
		if not history_count then
			return string.format('{"%s": %d}', 'code', 300602)
		end
		if (history_count + current_purchase_count > per_account_limit) then
			return string.format('{"%s": %d}', 'code', 300502)
		end
	end

	for index, ticket_count in ipairs(ticket_count_list) do

		local ticket_remain_number_hash_key =
			ticket_count.programTicketRemainNumberHashKey

		local ticket_category_id = ticket_count.ticketCategoryId
		local count = ticket_count.ticketCount

		-- 数量必须是正整数：count <= 0 时旧实现会「校验通过」，随后 hincrby "-"..count
		-- 变成给库存加数（负数取反），把一次异常请求变成白送库存。
		if not count or count <= 0 then
			return string.format('{"%s": %d}', 'code', 300101)
		end

		-- 从 Redis 获取当前票档余票。
		local remain_number_str =
			redis.call('hget',
				ticket_remain_number_hash_key,
				tostring(ticket_category_id))

		-- 余票 hash 整个 key 都不在：缓存过期、被 reset、Redis 重启后的重建窗口。
		-- 但只有在同票档「锁定集合」也为空时才认作缓存未就绪——否则重建会用 DB 里的未售
		-- 数据把「已锁定但还没支付」的座位复活（DB 尚未扣减），这是超卖。
		if not remain_number_str then
			local lock_hash_key_for_remain = ticket_count.seatLockHashKey
			if redis.call('exists', ticket_remain_number_hash_key) == 0 then
				-- 余票 hash 整段不在：缓存过期/被重置/重建窗口，一律按「缓存未就绪」让调用方重建重试。
				-- 旧实现在「锁定区还有座位」时会降级成 300204（票档不存在），
				-- 而那恰恰是最需要重建的场景：调用方据此既不重建也不重试，直接给用户报「票档不存在」。
				return string.format('{"%s": %d}', 'code', 300602)
			end
			-- hash 还在、只有这个 field 缺失：票档确实不存在。
			return string.format('{"%s": %d}', 'code', 300204)
		end

		local remain_number = tonumber(remain_number_str)

		-- 余票不足，直接失败。
		if (count > remain_number) then
			return string.format('{"%s": %d}', 'code', 300307)
		end

		-- 先记录本次票档库存变化，后面统一写入流水。
		local ticket_category_record = {}
		ticket_category_record.ticketCategoryId = ticket_category_id
		ticket_category_record.beforeAmount = remain_number
		ticket_category_record.afterAmount = remain_number - count
		ticket_category_record.changeAmount = count

		table.insert(ticket_category_record_list, ticket_category_record)
	end

	-- 第二阶段：校验座位。
	local seat_data_list = cjson.decode(ARGV[2])
	local seat_index = 0

	for index, seatData in pairs(seat_data_list) do

		local seat_no_sold_hash_key = seatData.seatNoSoldHashKey
		-- 锁定/已售集合的 key（已拼好），失败时用来分辨“已被抢”还是“不存在”
		local seat_lock_hash_key = seatData.seatLockHashKey
		local seat_sold_hash_key = seatData.seatSoldHashKey
		local seat_dto_list = cjson.decode(seatData.seatDataList)

		-- 自动配座模式：在 Lua 内基于 avail_bm 连续段扫描选座（原子，无 JVM 票档锁）
		if seatData.autoMode then
			if not bitset_enabled then
				return string.format('{"%s": %d}', 'code', 300602)
			end
			local category_id = seatData.ticketCategoryId
			local avail_bm_key = string.format(avail_bm_template, program_id, category_id)
			local raw = redis.call('GET', avail_bm_key)
			if not raw or #raw == 0 then
				return string.format('{"%s": %d}', 'code', 300602)
			end
			local need_count = tonumber(seatData.autoCount) or 1
			local picked = scan_auto_indices(raw, seatData.segments or '', need_count, order_number)
			if not picked then
				return string.format('{"%s": %d}', 'code', 300303)
			end
			local filtered = {}
			for _, seat_dto in ipairs(seat_dto_list) do
				if seat_dto.denseIdx and picked[tonumber(seat_dto.denseIdx)] then
					table.insert(filtered, seat_dto)
				end
			end
			if #filtered < need_count then
				return string.format('{"%s": %d}', 'code', 300303)
			end
			seat_dto_list = filtered
		end

		for index2, seat_dto in ipairs(seat_dto_list) do
			seat_index = seat_index + 1

			local id = seat_dto.id
			local seat_dto_price = seat_dto.price

			local seat_key = tostring(id)
			local dense_idx = seat_dto.denseIdx and tonumber(seat_dto.denseIdx) or nil
			local seat_avail_bm_key = nil
			local seat_sold_bm_key = nil
			local seat_owner_cat_key = nil
			if bitset_enabled and dense_idx then
				seat_avail_bm_key = string.format(avail_bm_template, program_id, seat_dto.ticketCategoryId)
				seat_sold_bm_key = string.format(sold_bm_template, program_id, seat_dto.ticketCategoryId)
				if owner_cat_template and owner_cat_template ~= '' and owner_cat_template ~= 'null' then
					seat_owner_cat_key = string.format(owner_cat_template, program_id, seat_dto.ticketCategoryId)
				end
			end
			if seen_seat_ids[seat_key] then
				return string.format('{"%s": %d}', 'code', 300308)
			end
			seen_seat_ids[seat_key] = true

			-- 位图为权威座位状态：位图 key 存在时按位校验（可售=1；不可售再分辨已售/已锁）。
			local seat_vo_str = nil
			if seat_avail_bm_key then
				local avail_exists = redis.call('exists', seat_avail_bm_key)
				local sold_exists = redis.call('exists', seat_sold_bm_key)
				if avail_exists == 1 or sold_exists == 1 then
					if redis.call('getbit', seat_avail_bm_key, dense_idx) == 0 then
						if redis.call('getbit', seat_sold_bm_key, dense_idx) == 1 then
							return string.format('{"%s": %d}', 'code', 300302)
						end
						return string.format('{"%s": %d}', 'code', 300301)
					end
					seat_vo_str = redis.call('hget', seat_no_sold_hash_key, tostring(id))
				end
			end
			if not seat_vo_str then
				seat_vo_str = redis.call('hget', seat_no_sold_hash_key, tostring(id))
			end

			-- 座位不在“未售”集合里。
			-- 注意：座位一旦被锁就会从未售集合里删掉，所以并发抢同一个座位时，
			-- 后到的请求拿到的是 nil——如果直接回 300203（座位不存在），
			-- 就把“被别人抢先了”误报成“这个座位不存在”，用户看到的原因不对、
			-- 失败归因也会跟着错。所以这里再查一眼锁定/已售集合，把原因说准。
			if not seat_vo_str then
				if redis.call('hexists', seat_lock_hash_key, tostring(id)) == 1 then
					return string.format('{"%s": %d}', 'code', 300301)
				end
				if redis.call('hexists', seat_sold_hash_key, tostring(id)) == 1 then
					return string.format('{"%s": %d}', 'code', 300302)
				end
				-- 三区 hash 全都不存在：缓存整段缺失（重建窗口），不是「座位不存在」。
				-- 交给调用方重建缓存后重试；只要还有任一区存在，就按真实原因失败。
				if (redis.call('exists', seat_no_sold_hash_key) == 0
					and redis.call('exists', seat_lock_hash_key) == 0
					and redis.call('exists', seat_sold_hash_key) == 0) then
					return string.format('{"%s": %d}', 'code', 300602)
				end
				return string.format('{"%s": %d}', 'code', 300203)
			end

			local seat_vo = cjson.decode(seat_vo_str)

			-- 座位已经被其他请求锁定或售出，直接失败。
			if (seat_vo.sellStatus == 2) then
				return string.format('{"%s": %d}', 'code', 300301)
			end

			if (seat_vo.sellStatus == 3) then
				return string.format('{"%s": %d}', 'code', 300302)
			end

			-- 用请求 DTO 的字符串 ID 覆盖缓存 JSON 中可能已经损失精度的 number。
			-- 这是 G1 的关键：后续所有 HSET/HMSET/流水都只使用 seat_dto 的字符串值。
			seat_vo.id = id
			seat_vo.programId = program_id
			seat_vo.ticketCategoryId = seat_dto.ticketCategoryId
			no_sold_hash_by_category[tostring(seat_dto.ticketCategoryId)] = seat_no_sold_hash_key
			lock_hash_by_category[tostring(seat_dto.ticketCategoryId)] = seat_lock_hash_key

			-- 记下位图元数据，供提交阶段原子置位。
			seat_vo._denseIdx = dense_idx
			seat_vo._availBmKey = seat_avail_bm_key
			seat_vo._soldBmKey = seat_sold_bm_key
			seat_vo._ownerCatKey = seat_owner_cat_key
			-- 校验通过，加入最终购买座位列表。
			table.insert(purchase_seat_list, seat_vo)

			-- 校验请求价格与缓存价格必须一致（防御性一致性：既拦截高价也拦截低价篡改）。
			-- 用容差比较规避浮点累加漂移导致的误判。
			total_seat_dto_price =
				total_seat_dto_price + seat_dto_price

			total_seat_vo_price =
				total_seat_vo_price + seat_vo.price

			if (math.abs(total_seat_dto_price - total_seat_vo_price) > 0.001) then
				return string.format('{"%s": %d}', 'code', 300103)
			end

			-- 构建座位状态变更流水，并绑定购票人。
			-- 优先使用每个座位自身携带的 ticketUserId，彻底解决跨票档打乱顺序的问题；无则按下标兜底
			local matched_ticket_user_id = seat_dto.ticketUserId
			if not matched_ticket_user_id and ticket_user_id_list then
				matched_ticket_user_id = ticket_user_id_list[seat_index]
			end

			for index3, ticket_category_record in pairs(ticket_category_record_list) do
				if ticket_category_record.ticketCategoryId == seat_dto.ticketCategoryId then

					if not ticket_category_record.seatRecordList then
						ticket_category_record.seatRecordList = {}
					end

					local seat_record = {}
					seat_record.ticketCategoryId = seat_dto.ticketCategoryId
					seat_record.seatId = id
					seat_record.beforeStatus = seat_vo.sellStatus
					seat_record.afterStatus = target_sell_status
					seat_record.ticketUserId = matched_ticket_user_id

					seat_vo.ticketUserId = matched_ticket_user_id

					table.insert(
						ticket_category_record.seatRecordList,
						seat_record)
				end
			end
		end
	end
end

-- 第三阶段：所有校验通过，开始执行真正的数据变更。
-- 从这里开始不再返回业务校验错误，保证扣库存、迁移座位、写流水处于同一个 Lua 原子执行过程中。

-- 按票档整理座位 ID，用于从“未售座位”Hash 中批量删除。
local seat_id_list = {}
local owner_hash_key = string.format(owner_key_template, program_id)

-- 按票档整理完整座位数据，用于批量写入“锁定座位”Hash。
local seat_data_list = {}

for index, seat in ipairs(purchase_seat_list) do
	local seat_id = seat.id
	local ticket_category_id = seat.ticketCategoryId

	if not seat_id_list[ticket_category_id] then
		seat_id_list[ticket_category_id] = {}
	end

	table.insert(
		seat_id_list[ticket_category_id],
		tostring(seat_id))

	if not seat_data_list[ticket_category_id] then
		seat_data_list[ticket_category_id] = {}
	end

	-- 座位状态修改为“锁定”，准备写入锁定座位 Hash。
	seat.sellStatus = target_sell_status

	-- Hash 的 field 先放座位 ID，再放对应的座位 JSON。
	table.insert(
		seat_data_list[ticket_category_id],
		tostring(seat_id))

	table.insert(
		seat_data_list[ticket_category_id],
		cjson.encode(seat))
end

-- 第四阶段：扣减各票档余票。
for index, ticket_count in ipairs(ticket_count_list) do

	local ticket_remain_number_hash_key =
		ticket_count.programTicketRemainNumberHashKey

	local ticket_category_id = ticket_count.ticketCategoryId
	local count = ticket_count.ticketCount

	redis.call(
		'hincrby',
		ticket_remain_number_hash_key,
		ticket_category_id,
		"-" .. count)
	apply_expire_if_absent(ticket_remain_number_hash_key, cache_expire_seconds)
end

-- 原子累加单账号购买数量，并设置默认30分钟TTL
if (per_account_limit > 0 and account_order_count_key and account_order_count_key ~= "#") then
	redis.call('incrby', account_order_count_key, current_purchase_count)
	if redis.call('ttl', account_order_count_key) < 0 then
		redis.call('expire', account_order_count_key, 1800)
	end
end

-- 第五阶段（位图权威）：对每个座位原子置 avail=0 并写票档 owner（denseIdx -> orderNumber）。
for index, seat in ipairs(purchase_seat_list) do
	if seat._availBmKey and seat._denseIdx then
		redis.call('setbit', seat._availBmKey, seat._denseIdx, 0)
		if seat._ownerCatKey then
			redis.call('hset', seat._ownerCatKey, tostring(seat._denseIdx), order_number)
		end
	end
	seat._denseIdx = nil
	seat._availBmKey = nil
	seat._soldBmKey = nil
	seat._ownerCatKey = nil
end

-- 第五阶段（Hash 双写读模型）：将座位从“未售”迁移到“锁定”。
-- 先删除未售状态，再写入锁定状态，避免同一座位同时存在于两个集合。
for ticket_category_id, seat_id_array in pairs(seat_id_list) do
	redis.call(
		'hdel',
		no_sold_hash_by_category[tostring(ticket_category_id)],
		unpack(seat_id_array))
end

for ticket_category_id, seat_data_array in pairs(seat_data_list) do
	local seat_lock_hash_key = lock_hash_by_category[tostring(ticket_category_id)]
	redis.call('hmset', seat_lock_hash_key, unpack(seat_data_array))
	for i = 1, #seat_data_array, 2 do
		redis.call('hset', owner_hash_key, seat_data_array[i], order_number)
	end
	apply_expire_if_absent(seat_lock_hash_key, cache_expire_seconds)
end
apply_expire_if_absent(owner_hash_key, cache_expire_seconds)

-- 座位图版本号：每次座位状态迁移都自增，选座页据此做 If-None-Match 增量拉取。
-- 放在所有变更之后，保证版本号变化时数据一定已经可见。
if seat_version_key and seat_version_key ~= '' and seat_version_key ~= 'null' then
	-- 逐票档版本（精细失效）+ 节目级版本（选座页 ETag 一次读取即可覆盖全部票档）。
	redis.call('incr', string.format(seat_version_key, program_id, 'all'))
	apply_expire_if_absent(string.format(seat_version_key, program_id, 'all'), cache_expire_seconds)
	for ticket_category_id in pairs(seat_data_list) do
		local version_key = string.format(seat_version_key, program_id, ticket_category_id)
		redis.call('incr', version_key)
		apply_expire_if_absent(version_key, cache_expire_seconds)
	end
end

-- 第六阶段：使用 Redis 服务端时间写入流水。
-- 使用 Redis TIME，避免应用服务器之间存在时钟偏差。
local time = redis.call("time")
local currentTimeMillis =
	(time[1] * 1000) + math.floor(time[2] / 1000)

-- orderNumber / userId 一并落进流水：
-- 进程在「Lua 成功 → 发 Kafka」之间被 kill 时，这条流水是唯一留下的痕迹。
-- 没有 orderNumber 就无法反查订单是否存在，没有 userId 就无法走 user_id 索引点查
-- （只有 orderNumber 时只能广播 16 张表）。两者都只是多写两个字段，不增加任何 Redis 命令。
local purchase_record = {
	recordType = record_type,
	timestamp = currentTimeMillis,
	orderNumber = order_number,
	userId = record_user_id,
	ticketCategoryRecordList = ticket_category_record_list
}

local program_record_hash_key = string.format(record_hash_key, program_id)
redis.call('hset', program_record_hash_key, identifier_id, cjson.encode(purchase_record))
apply_expire_if_absent(program_record_hash_key, record_expire_seconds)


-- 第七阶段：返回执行结果和锁定后的座位信息。
return string.format(
	'{"%s": %d, "%s": %s}',
	'code',
	0,
	'purchaseSeatList',
	cjson.encode(purchase_seat_list))