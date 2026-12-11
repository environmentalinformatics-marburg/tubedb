package tsdb.usecase;


import tsdb.TsDB;
import tsdb.TsDBFactory;
import tsdb.graph.QueryPlan;
import tsdb.graph.QueryPlanGenerators.QualitySettings;
import tsdb.graph.node.Node;
import tsdb.util.AggregationInterval;
import tsdb.util.DataQuality;
import tsdb.util.iterator.TsIterator;

public class TestingInterpolatedAverageLinear {

	public static void main(String[] args) {
		TsDB tsdb = TsDBFactory.createDefault();
		
		String plotID = "AEW05";
		String[] columnNames = new String[]{"Ta_200","Ts_50"};
		AggregationInterval aggregationInterval = AggregationInterval.HOUR;
		DataQuality dataQuality = DataQuality.PHYSICAL;
		boolean interpolated = true;;
		Node node = QueryPlan.plot(tsdb, plotID, columnNames, aggregationInterval, QualitySettings.ofDataQuality(dataQuality), interpolated);


		TsIterator it = node.get(null, null);

		while(it.hasNext()) {
			System.out.println(it.next());
		}

	}
}
