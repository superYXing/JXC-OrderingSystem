package org.linlinjava.litemall.wx.web;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.linlinjava.litemall.core.util.RegexUtil;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.domain.JxcAddressLocationRow;
import org.linlinjava.litemall.db.domain.LitemallAddress;
import org.linlinjava.litemall.db.dao.JxcAddressMapper;
import org.linlinjava.litemall.db.service.LitemallAddressService;
import org.linlinjava.litemall.db.service.LitemallRegionService;
import org.linlinjava.litemall.wx.annotation.LoginUser;
import org.linlinjava.litemall.wx.dto.JxcAddressLocationPayload;
import org.linlinjava.litemall.wx.dto.JxcAddressSaveCommand;
import org.linlinjava.litemall.wx.dto.JxcAddressView;
import org.linlinjava.litemall.wx.service.GetRegionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户收货地址服务
 */
@RestController
@RequestMapping("/wx/address")
@Validated
public class WxAddressController extends GetRegionService {
	private final Log logger = LogFactory.getLog(WxAddressController.class);

	@Autowired
	private LitemallAddressService addressService;

	@Autowired
	private LitemallRegionService regionService;

	@Autowired
	private JxcAddressMapper jxcAddressMapper;


	/**
	 * 用户收货地址列表
	 *
	 * @param userId 用户ID
	 * @return 收货地址列表
	 */
	@GetMapping("list")
	public Object list(@LoginUser Integer userId) {
		if (userId == null) {
			return ResponseUtil.unlogin();
		}
		List<LitemallAddress> addressList = addressService.queryByUid(userId);
		return ResponseUtil.okList(mergeLocations(addressList));
	}

	/**
	 * 收货地址详情
	 *
	 * @param userId 用户ID
	 * @param id     收货地址ID
	 * @return 收货地址详情
	 */
	@GetMapping("detail")
	public Object detail(@LoginUser Integer userId, @NotNull Integer id) {
		if (userId == null) {
			return ResponseUtil.unlogin();
		}

		LitemallAddress address = addressService.query(userId, id);
		if (address == null) {
			return ResponseUtil.badArgumentValue();
		}
		return ResponseUtil.ok(mergeLocations(List.of(address)).get(0));
	}

	private Object validate(LitemallAddress address) {
		String name = address.getName();
		if (StringUtils.isEmpty(name)) {
			return ResponseUtil.badArgument();
		}

		// 测试收货手机号码是否正确
		String mobile = address.getTel();
		if (StringUtils.isEmpty(mobile)) {
			return ResponseUtil.badArgument();
		}
		if (!RegexUtil.isMobileSimple(mobile)) {
			return ResponseUtil.badArgument();
		}

		String province = address.getProvince();
		if (StringUtils.isEmpty(province)) {
			return ResponseUtil.badArgument();
		}

		String city = address.getCity();
		if (StringUtils.isEmpty(city)) {
			return ResponseUtil.badArgument();
		}

		String county = address.getCounty();
		if (StringUtils.isEmpty(county)) {
			return ResponseUtil.badArgument();
		}


		String areaCode = address.getAreaCode();
		if (StringUtils.isEmpty(areaCode)) {
			return ResponseUtil.badArgument();
		}

		String detailedAddress = address.getAddressDetail();
		if (StringUtils.isEmpty(detailedAddress)) {
			return ResponseUtil.badArgument();
		}

		Boolean isDefault = address.getIsDefault();
		if (isDefault == null) {
			return ResponseUtil.badArgument();
		}
		return null;
	}

	/**
	 * 添加或更新收货地址
	 * <p>
	 * location 三态语义见 {@link JxcAddressSaveCommand}：旧客户端省略字段时不动已存选点，
	 * 新客户端传 null 清除、传对象整体覆盖（校验坐标成对与范围）。
	 *
	 * @param userId  用户ID
	 * @param command 用户收货地址保存命令
	 * @return 添加或更新操作结果
	 */
	@org.springframework.transaction.annotation.Transactional
	@PostMapping("save")
	public Object save(@LoginUser Integer userId, @RequestBody JxcAddressSaveCommand command) {
		if (userId == null) {
			return ResponseUtil.unlogin();
		}
		LitemallAddress address = command;
		Object error = validate(address);
		if (error != null) {
			return error;
		}

        // Persist only fields controlled by the address form.
        LitemallAddress clean = new LitemallAddress();
        clean.setId(address.getId());
        clean.setName(address.getName());
        clean.setTel(address.getTel());
        clean.setProvince(address.getProvince());
        clean.setCity(address.getCity());
        clean.setCounty(address.getCounty());
        clean.setAreaCode(address.getAreaCode());
        clean.setAddressDetail(address.getAddressDetail());
        clean.setIsDefault(address.getIsDefault());
        address = clean;

		if (address.getId() == null || address.getId().equals(0)) {
			if (address.getIsDefault()) {
				// 重置其他收货地址的默认选项
				addressService.resetDefault(userId);
			}

			address.setId(null);
			address.setUserId(userId);
			addressService.add(address);
		} else {
			LitemallAddress litemallAddress = addressService.query(userId, address.getId());
			if (litemallAddress == null) {
				return ResponseUtil.badArgumentValue();
			}

			if (address.getIsDefault()) {
				// 重置其他收货地址的默认选项
				addressService.resetDefault(userId);
			}

			address.setUserId(userId);
			if (addressService.update(address) != 1) {
				throw new IllegalStateException("Address update failed");
			}
		}

		// M1：基础地址落库后再处理选点三态（同一事务，失败整体回滚）
		if (command.getLocationMode() == JxcAddressSaveCommand.LOCATION_CLEAR) {
			jxcAddressMapper.clearLocation(address.getId());
		} else if (command.getLocationMode() == JxcAddressSaveCommand.LOCATION_SET) {
			JxcAddressLocationPayload location = command.getLocation();
			Object locationError = validateLocation(location);
			if (locationError != null) {
				return locationError;
			}
			jxcAddressMapper.upsertLocation(address.getId(),
					trimToNull(location.getLocationName()),
					trimToNull(location.getLocationAddress()),
					location.getLatitude(),
					location.getLongitude());
		}
		// LOCATION_ABSENT：旧客户端省略字段，不碰已存选点

		return ResponseUtil.ok(address.getId());
	}

	/**
	 * 选点负载校验（M1）：坐标必须成对、GCJ-02 范围内；文本长度按列宽截断前拒绝。
	 * 非数值坐标在 Jackson 绑定阶段已被拒绝（400），这里只做范围与结构校验。
	 */
	private Object validateLocation(JxcAddressLocationPayload location) {
		BigDecimal latitude = location.getLatitude();
		BigDecimal longitude = location.getLongitude();
		if ((latitude == null) != (longitude == null)) {
			// 缺半组：一有一无按参数错误拒绝
			return ResponseUtil.badArgumentValue();
		}
		if (latitude != null) {
			if (latitude.compareTo(BigDecimal.valueOf(-90)) < 0 || latitude.compareTo(BigDecimal.valueOf(90)) > 0) {
				return ResponseUtil.badArgumentValue();
			}
			if (longitude.compareTo(BigDecimal.valueOf(-180)) < 0 || longitude.compareTo(BigDecimal.valueOf(180)) > 0) {
				return ResponseUtil.badArgumentValue();
			}
		}
		if (location.getLocationName() != null && location.getLocationName().length() > 127) {
			return ResponseUtil.badArgumentValue();
		}
		if (location.getLocationAddress() != null && location.getLocationAddress().length() > 255) {
			return ResponseUtil.badArgumentValue();
		}
		return null;
	}

	private static String trimToNull(String value) {
		if (value == null) {
			return null;
		}
		String trimmed = value.trim();
		return trimmed.isEmpty() ? null : trimmed;
	}

	/** 列表/详情读回：合并 4 个地点字段为视图对象（无选点的地址 4 字段为 null）。 */
	private List<JxcAddressView> mergeLocations(List<LitemallAddress> addressList) {
		List<JxcAddressView> views = new ArrayList<>(addressList.size());
		if (addressList.isEmpty()) {
			return views;
		}
		List<Integer> addressIds = new ArrayList<>(addressList.size());
		for (LitemallAddress item : addressList) {
			addressIds.add(item.getId());
		}
		Map<Integer, JxcAddressLocationRow> locationMap = new HashMap<>();
		for (JxcAddressLocationRow row : jxcAddressMapper.selectLocationsByAddressIds(addressIds)) {
			locationMap.put(row.getAddressId(), row);
		}
		for (LitemallAddress item : addressList) {
			views.add(JxcAddressView.from(item, locationMap.get(item.getId())));
		}
		return views;
	}

	/**
	 * 删除收货地址
	 *
	 * @param userId  用户ID
	 * @param address 用户收货地址，{ id: xxx }
	 * @return 删除操作结果
	 */
	@PostMapping("delete")
	public Object delete(@LoginUser Integer userId, @RequestBody LitemallAddress address) {
		if (userId == null) {
			return ResponseUtil.unlogin();
		}
		Integer id = address.getId();
		if (id == null) {
			return ResponseUtil.badArgument();
		}
		LitemallAddress litemallAddress = addressService.query(userId, id);
		if (litemallAddress == null) {
			return ResponseUtil.badArgumentValue();
		}

		addressService.delete(id);
		return ResponseUtil.ok();
	}
}