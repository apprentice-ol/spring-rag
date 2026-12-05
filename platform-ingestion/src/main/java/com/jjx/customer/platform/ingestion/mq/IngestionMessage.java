package com.jjx.customer.platform.ingestion.mq;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 异步入库业务事件（纯 POJO，无 MQ 框架依赖）。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class IngestionMessage {

    /** 任务唯一标识 */
    private String taskId;

    /** 关联文档标识 */
    private String docId;

    /**
     * @deprecated 滚动发布兼容字段：旧版消息只带本地临时路径，升级期在途消息靠它读回。
     *              新消息一律写 {@link #storageKey}；消费端优先 storageKey、缺失时回退本字段。
     */
    @Deprecated
    private String filePath;

    /** 原始文件名 */
    private String filename;

    /** MIME 类型 */
    private String mimeType;

    /** 所属集合 ID（可空，NULL=独立文件，未归入任何集合） */
    private Long collectionId;

    /**
     * 可见范围（PUBLIC / PRIVATE，可空默认 PUBLIC）。MQ 消费线程无登录态，
     * 归集合时以集合口径为准，此字段只对独立文档生效。
     */
    private String visibility;

    /**
     * 属主用户 id（生产侧捕获当前登录用户写入；消费线程无登录态，靠它回填 owner_user_id）。
     */
    private String ownerUserId;

    /**
     * 文件在存储服务中的 key（{@link com.jjx.customer.platform.storage.service.FileStorageService#openStream}
     * 可直接按它读回）。走对象存储后跨实例可达，消费实例不必与生产者同机。
     */
    private String storageKey;
}
