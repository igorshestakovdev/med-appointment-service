package com.uphill.appointments.api.dto.delivery;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ListDeliveryTasksResponse {

    private List<DeliveryTaskData> items;
}
