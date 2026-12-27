--- programDataCreateOrderResolution.lua — 下单锁座 + 余票扣减（Bitset 位图权威）
---
--- KEYS[1] : type（恒为 1）
--- KEYS[2..3] : 未使用（固定占位）
--- KEYS[4] : program_id
--- KEYS[5] : 记录 hash key 模板
--- KEYS[6] : 记录标识
--- KEYS[7] : 记录类型
--- KEYS[8] : 单账号限购 key
--- KEYS[9] : 未使用（固定占位）
--- ARGV[1] : 票档/数量列表 JSON
--- ARGV[2] : 座位数据 JSON（显式座位目录或 autoMode 精简段描述 + seatIds）
--- ARGV[3] : 购票人 id 列表 JSON
--- ARGV[4] : 单账号限购数量（0 表示不限购）
--- ARGV[5] : 本次购买数量
--- ARGV[6] : 座位/余票 hash 有效期（秒）
--- ARGV[7] : 流水 hash 有效期（秒）
--- ARGV[8] : orderNumber
--- ARGV[9] : 座位图版本号 key 模板（%s/%s）
--- ARGV[10] : userId
--- ARGV[11] : avail_bm key 模板（%s/%s = programId/ticketCategoryId）
--- ARGV[12] : sold_bm key 模板
--- ARGV[13] : 票档 owner_cat key 模板
--- ARGV[14] : 未使用（调用方固定占位，同 ARGV[9]）
---
--- 返回：JSON 字符串。成功 {"code":0,"purchaseSeatList":[...]}；
--- 失败 {"code":<BaseCode 码值>}：400703 订单号缺失、300101 票档数量非法、300602 缓存未就绪、
--- 300204 票档不存在、300307 余票不足、300502 超过单账号限购、300303 无可用连续座位、
--- 300302 座位已售、300301 座位已锁、300308 座位重复、300103 价格不一致。
---
--- 位图为权威座位状态：可售 bit=1；锁座后 avail=0，owner_cat[denseIdx]=orderNumber。
--- 座位元数据来自座位目录（拓扑/DB）随请求传入。

local type = tonumber(KEYS[1])
local program_id = KEYS[4]
local record_hash_key = KEYS[5]
local identifier_id = KEYS[6]
local record_type = KEYS[7]
local account_order_count_key = KEYS[8]

local ticket_count_list = cjson.decode(ARGV[1])
local seat_data_list = cjson.decode(ARGV[2])
local ticket_user_id_list = cjson.decode(ARGV[3])
local per_account_limit = ARGV[4] and tonumber(ARGV[4]) or 0
local current_purchase_count = ARGV[5] and tonumber(ARGV[5]) or 0
local cache_expire_seconds = ARGV[6] and tonumber(ARGV[6]) or 0
local record_expire_seconds = ARGV[7] and tonumber(ARGV[7]) or 0
local order_number = ARGV[8]
local seat_version_key = ARGV[9]
local record_user_id = ARGV[10]
local avail_bm_template = ARGV[11]
local sold_bm_template = ARGV[12]
local owner_cat_template = ARGV[13]

-- 参数守卫：订单号缺失按锁座状态冲突处理；type 必须为 1（下单锁座）
if not order_number or order_number == '' or order_number == 'null' then
	return string.format('{"%s": %d}', 'code', 400703)
end
if type ~= 1 then
	return string.format('{"%s": %d}', 'code', 300101)
end
if (not cache_expire_seconds or cache_expire_seconds <= 0) then
	cache_expire_seconds = 1800
end
if (not record_expire_seconds or record_expire_seconds <= 0) then
	record_expire_seconds = 604800
end

local function apply_expire_if_absent(hash_key, expire_seconds)
	if (redis.call('ttl', hash_key) < 0) then
		redis.call('expire', hash_key, expire_seconds)
	end
end

local function getbit_raw(raw, idx)
	local byte_index = math.floor(idx / 8) + 1
	local bit_pos = 7 - (idx % 8)
	if #raw < byte_index then return 0 end
	return math.floor(string.byte(raw, byte_index) / (2 ^ bit_pos)) % 2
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

--- 位图自动连座分配：按物理连续段扫描 avail_bm，Tier0 恰好填满 > Tier1 防孤座 > Tier2 兜底
local function scan_auto_indices(raw, descriptor, need_count, order_number)
	local segments = parse_segments(descriptor)
	if #segments == 0 then return nil end
	local tail = tonumber(string.sub(order_number, -6)) or 0
	local start_seg = (tail % #segments) + 1
	local tier0, tier1, tier2 = nil, nil, nil
	local masks = {128, 64, 32, 16, 8, 4, 2, 1}
	local raw_len = #raw
	local function record_run(run_start, run_len)
		if run_len < need_count then return end
		if run_len == need_count and not tier0 then
			tier0 = run_start
		elseif run_len >= need_count + 2 and not tier1 then
			tier1 = run_start
		elseif run_len == need_count + 1 and not tier2 then
			tier2 = run_start
		end
	end
	for offset = 0, #segments - 1 do
		local seg = segments[((start_seg - 1 + offset) % #segments) + 1]
		local seg_start = seg.startBit
		local seg_end = seg.startBit + seg.length
		local run_start = -1
		local run_len = 0
		if seg_end > seg_start then
			local first_byte = math.floor(seg_start / 8) + 1
			local last_byte = math.floor((seg_end - 1) / 8) + 1
			for bi = first_byte, last_byte do
				if bi > raw_len then break end
				local b = string.byte(raw, bi)
				local base = (bi - 1) * 8
				local from = seg_start > base and seg_start or base
				local to = (seg_end - 1) < (base + 7) and (seg_end - 1) or (base + 7)
				for i = from, to do
					local mask = masks[(i % 8) + 1]
					local is_free = (b % (mask + mask)) >= mask
					if is_free then
						if run_start < 0 then run_start = i end
						run_len = run_len + 1
					else
						if run_len > 0 then
							record_run(run_start, run_len)
							if tier0 then break end
						end
						run_start = -1
						run_len = 0
					end
				end
				if tier0 then break end
			end
		end
		if not tier0 and run_len > 0 then
			record_run(run_start, run_len)
		end
		if tier0 then break end
	end
	local chosen = tier0 or tier1 or tier2
	if not chosen then return nil end
	local picked = {}
	for i = 0, need_count - 1 do
		picked[i + 1] = chosen + i
	end
	return picked
end

-- 按票档聚合购买数量：同一票档多座位合并为一条余票扣减记录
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

local purchase_seat_list = {}
local ticket_category_record_list = {}
local seen_seat_ids = {}
local seen_dense = {}

-- 第一阶段：票档、余票、限购校验
if (per_account_limit > 0 and account_order_count_key and account_order_count_key ~= "#") then
	local history_count_str = redis.call('get', account_order_count_key)
	if not history_count_str then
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
	local ticket_remain_number_hash_key = ticket_count.programTicketRemainNumberHashKey
	local ticket_category_id = ticket_count.ticketCategoryId
	local count = tonumber(ticket_count.ticketCount)
	if not count or count <= 0 or count ~= ticket_count.ticketCount then
		return string.format('{"%s": %d}', 'code', 300101)
	end
	local remain_number_str = redis.call('hget', ticket_remain_number_hash_key, tostring(ticket_category_id))
	if not remain_number_str then
		return string.format('{"%s": %d}', 'code', 300204)
	end
	local remain_number = tonumber(remain_number_str)
	if (count > remain_number) then
		return string.format('{"%s": %d}', 'code', 300307)
	end
	local ticket_category_record = {
		ticketCategoryId = ticket_category_id,
		beforeAmount = remain_number,
		afterAmount = remain_number - count,
		changeAmount = count,
		seatRecordList = {}
	}
	table.insert(ticket_category_record_list, ticket_category_record)
end

-- 第二阶段：座位校验（位图权威 + 目录元数据/价格一致性）
-- autoMode：按拓扑连续段扫描 avail_bm 自动配座（scan_auto_indices），选不到返回 300303；
-- 显式座位：校验位图存在（300602）、可售位（已售 300302 / 已锁 300301）、价格一致（300103）、
-- 同票档 denseIdx 不重复（300308），并按 seat_index 顺序匹配购票人。
local record_by_category = {}
for _, ticket_category_record in ipairs(ticket_category_record_list) do
	record_by_category[tostring(ticket_category_record.ticketCategoryId)] = ticket_category_record
end

local seat_index = 0
for _, seatData in ipairs(seat_data_list) do
	if seatData.autoMode then
		local category_id = tostring(seatData.ticketCategoryId)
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
		local wanted = {}
		for _, dense_idx in ipairs(picked) do wanted[dense_idx] = true end
		local picked_ids = {}
		local picked_count = 0
		local pos = -1
		for seat_id in string.gmatch(seatData.seatIds or '', '([^,]+)') do
			pos = pos + 1
			if wanted[pos] then
				picked_ids[pos] = seat_id
				picked_count = picked_count + 1
				if picked_count >= need_count then break end
			end
		end
		if picked_count < need_count then
			return string.format('{"%s": %d}', 'code', 300303)
		end
		for _, dense_idx in ipairs(picked) do
			seat_index = seat_index + 1
			local id = picked_ids[dense_idx]
			local seat_key = tostring(id)
			if seen_seat_ids[seat_key] then
				return string.format('{"%s": %d}', 'code', 300308)
			end
			seen_seat_ids[seat_key] = true
			local dense_key = category_id .. ":" .. tostring(dense_idx)
			if seen_dense[dense_key] then
				return string.format('{"%s": %d}', 'code', 300308)
			end
			seen_dense[dense_key] = true
			local matched_ticket_user_id = ticket_user_id_list and ticket_user_id_list[seat_index] or nil
			local seat_vo = {
				id = string.format('%s', tostring(id)),
				programId = program_id,
				ticketCategoryId = category_id,
				ticketUserId = matched_ticket_user_id,
				sellStatus = 2,
				denseIdx = dense_idx
			}
			table.insert(purchase_seat_list, seat_vo)
			local ticket_category_record = record_by_category[category_id]
			if ticket_category_record then
				table.insert(ticket_category_record.seatRecordList, {
					ticketCategoryId = category_id,
					seatId = id,
					beforeStatus = 1,
					afterStatus = 2,
					ticketUserId = matched_ticket_user_id
				})
			end
		end
	else
		local seat_dto_list = cjson.decode(seatData.seatDataList)
		for _, seat_dto in ipairs(seat_dto_list) do
			seat_index = seat_index + 1
			local id = seat_dto.id
			local seat_key = tostring(id)
			if seen_seat_ids[seat_key] then
				return string.format('{"%s": %d}', 'code', 300308)
			end
			seen_seat_ids[seat_key] = true

			local dense_idx = seat_dto.denseIdx and tonumber(seat_dto.denseIdx) or nil
			if not dense_idx then
				return string.format('{"%s": %d}', 'code', 300602)
			end
			if seen_dense[tostring(seat_dto.ticketCategoryId) .. ":" .. tostring(dense_idx)] then
				return string.format('{"%s": %d}', 'code', 300308)
			end
			seen_dense[tostring(seat_dto.ticketCategoryId) .. ":" .. tostring(dense_idx)] = true

			local avail_bm_key = string.format(avail_bm_template, program_id, seat_dto.ticketCategoryId)
			local sold_bm_key = string.format(sold_bm_template, program_id, seat_dto.ticketCategoryId)
			if redis.call('exists', avail_bm_key) == 0 and redis.call('exists', sold_bm_key) == 0 then
				return string.format('{"%s": %d}', 'code', 300602)
			end
			if redis.call('getbit', avail_bm_key, dense_idx) == 0 then
				if redis.call('getbit', sold_bm_key, dense_idx) == 1 then
					return string.format('{"%s": %d}', 'code', 300302)
				end
				return string.format('{"%s": %d}', 'code', 300301)
			end

			if seat_dto.expectedPrice ~= nil and seat_dto.price ~= nil then
				if math.abs(tonumber(seat_dto.price) - tonumber(seat_dto.expectedPrice)) > 0.001 then
					return string.format('{"%s": %d}', 'code', 300103)
				end
			end

			local matched_ticket_user_id = seat_dto.ticketUserId
			if not matched_ticket_user_id and ticket_user_id_list then
				matched_ticket_user_id = ticket_user_id_list[seat_index]
			end
			local seat_vo = {
				id = string.format('%s', tostring(id)),
				programId = program_id,
				ticketCategoryId = seat_dto.ticketCategoryId,
				ticketUserId = matched_ticket_user_id,
				rowCode = seat_dto.rowCode,
				colCode = seat_dto.colCode,
				seatType = seat_dto.seatType,
				price = seat_dto.price,
				sellStatus = 2,
				denseIdx = dense_idx
			}
			table.insert(purchase_seat_list, seat_vo)
			local ticket_category_record = record_by_category[tostring(seat_dto.ticketCategoryId)]
			if ticket_category_record then
				table.insert(ticket_category_record.seatRecordList, {
					ticketCategoryId = seat_dto.ticketCategoryId,
					seatId = id,
					beforeStatus = 1,
					afterStatus = 2,
					ticketUserId = matched_ticket_user_id
				})
			end
		end
	end
end

-- 第三阶段：原子提交（位图置 0 + 票档 owner + 余票扣减 + 限购累加 + 版本 + 流水）
-- 先扣余票与限购（首次设置 1800s TTL），再置 avail=0 并写 owner_cat=orderNumber，
-- 最后递增座位图版本号并写节目操作流水（默认保留 7 天）。
for _, ticket_count in ipairs(ticket_count_list) do
	local record = record_by_category[tostring(ticket_count.ticketCategoryId)]
	if record then
		redis.call('hincrby', ticket_count.programTicketRemainNumberHashKey,
			tostring(ticket_count.ticketCategoryId), "-" .. ticket_count.ticketCount)
		apply_expire_if_absent(ticket_count.programTicketRemainNumberHashKey, cache_expire_seconds)
	end
end

if (per_account_limit > 0 and account_order_count_key and account_order_count_key ~= "#") then
	redis.call('incrby', account_order_count_key, current_purchase_count)
	if redis.call('ttl', account_order_count_key) < 0 then
		redis.call('expire', account_order_count_key, 1800)
	end
end

local moved_categories = {}
for _, seat in ipairs(purchase_seat_list) do
	local avail_bm_key = string.format(avail_bm_template, program_id, seat.ticketCategoryId)
	local owner_cat_key = string.format(owner_cat_template, program_id, seat.ticketCategoryId)
	redis.call('setbit', avail_bm_key, seat.denseIdx, 0)
	redis.call('hset', owner_cat_key, tostring(seat.denseIdx), order_number)
	apply_expire_if_absent(owner_cat_key, cache_expire_seconds)
	moved_categories[tostring(seat.ticketCategoryId)] = seat.ticketCategoryId
end

if seat_version_key and seat_version_key ~= '' and seat_version_key ~= 'null' then
	redis.call('incr', string.format(seat_version_key, program_id, 'all'))
	apply_expire_if_absent(string.format(seat_version_key, program_id, 'all'), cache_expire_seconds)
	for _, category_id in pairs(moved_categories) do
		local version_key = string.format(seat_version_key, program_id, category_id)
		redis.call('incr', version_key)
		apply_expire_if_absent(version_key, cache_expire_seconds)
	end
end

local time = redis.call("time")
local currentTimeMillis = (time[1] * 1000) + math.floor(time[2] / 1000)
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

-- 返回前清理内部字段
local return_seat_list = {}
for _, seat in ipairs(purchase_seat_list) do
	local item = {
		id = seat.id,
		programId = seat.programId,
		ticketCategoryId = seat.ticketCategoryId,
		ticketUserId = seat.ticketUserId,
		rowCode = seat.rowCode,
		colCode = seat.colCode,
		seatType = seat.seatType,
		price = seat.price,
		sellStatus = seat.sellStatus
	}
	table.insert(return_seat_list, item)
end

return string.format('{"%s": %d, "%s": %s}', 'code', 0, 'purchaseSeatList', cjson.encode(return_seat_list))
