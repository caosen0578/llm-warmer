package com.pab.ficc.ibp.modelgate.server.domain.entity;

import com.baomidou.mybatisplus.annotation.TableLogic;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 内部规范基础字段基类，所有业务实体继承。
 *
 * <p>字段与库表列对应（map-underscore-to-camel-case=true）：
 * <ul>
 *   <li>{@code creater}      → 创建人</li>
 *   <li>{@code create_time}  → 创建时间</li>
 *   <li>{@code updater}      → 修改人</li>
 *   <li>{@code update_time}  → 修改时间</li>
 *   <li>{@code is_del}       → 删除标志（0=未删除 1=已删除），逻辑删除字段</li>
 *   <li>{@code creater_um}   → 创建人 um 账号</li>
 *   <li>{@code updater_um}   → 更新人 um 账号</li>
 * </ul>
 *
 * <p>注意：
 * <ul>
 *   <li>{@code is_del} 标注 {@link TableLogic}，MyBatis-Plus 会把 {@code deleteById} 自动转为
 *       UPDATE is_del=1，并在所有查询自动追加 is_del=0 过滤。</li>
 *   <li>{@code update_time} 在库表 DDL 中仅有 DEFAULT CURRENT_TIMESTAMP（无 ON UPDATE），
 *       因此更新操作需在 service 层显式 setUpdateTime。</li>
 *   <li>{@code creater}/{@code updater}/{@code *_um} 需由当前登录用户上下文填充；
 *       本服务暂无鉴权上下文，默认留空，合并到 modelgate 后可统一通过 MetaObjectHandler 或拦截器注入。</li>
 * </ul>
 */
@Data
public abstract class BaseEntity {

    /** 创建人 */
    private String creater;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 修改人 */
    private String updater;

    /** 修改时间 */
    private LocalDateTime updateTime;

    /** 删除标志：0=未删除 1=已删除（逻辑删除，由 MyBatis-Plus 自动处理） */
    @TableLogic(value = "0", delval = "1")
    private String isDel;

    /** 创建人 um 账号 */
    private String createrUm;

    /** 更新人 um 账号 */
    private String updaterUm;
}
