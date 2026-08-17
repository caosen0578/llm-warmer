package com.pab.ficc.ibp.modelgate.server.service;

import com.pab.ficc.ibp.modelgate.server.domain.bo.CreateTaskRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.bo.UpdateTaskRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.entity.WarmTaskEntity;
import com.pab.ficc.ibp.modelgate.server.domain.vo.WarmTaskVO;

import java.util.List;

public interface WarmTaskService {

    Long create(CreateTaskRequestBO req);

    void update(UpdateTaskRequestBO req);

    void delete(Long id);

    WarmTaskVO getById(Long id);

    List<WarmTaskVO> listAll();

    List<WarmTaskEntity> listEnabledEntities();

    void updateStatus(Long id, String status);
}
