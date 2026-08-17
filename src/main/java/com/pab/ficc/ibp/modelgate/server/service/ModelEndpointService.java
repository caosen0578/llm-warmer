package com.pab.ficc.ibp.modelgate.server.service;

import com.pab.ficc.ibp.modelgate.server.domain.bo.CreateEndpointRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.bo.UpdateEndpointRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.entity.ModelEndpointEntity;
import com.pab.ficc.ibp.modelgate.server.domain.vo.EndpointVO;

import java.util.List;

public interface ModelEndpointService {

    Long create(CreateEndpointRequestBO req);

    void update(UpdateEndpointRequestBO req);

    void delete(Long id);

    EndpointVO getById(Long id);

    List<EndpointVO> listAll();

    ModelEndpointEntity getEntityById(Long id);
}
